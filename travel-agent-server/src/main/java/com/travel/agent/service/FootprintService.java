package com.travel.agent.service;

import com.travel.agent.dto.FootprintDtos;
import com.travel.agent.entity.Footprint;
import com.travel.agent.entity.FootprintPhoto;
import com.travel.agent.entity.ItineraryItem;
import com.travel.agent.entity.Trip;
import com.travel.agent.exception.BusinessException;
import com.travel.agent.repository.FootprintPhotoRepository;
import com.travel.agent.repository.FootprintRepository;
import com.travel.agent.repository.ItineraryItemRepository;
import com.travel.agent.repository.TravelDiaryRepository;
import com.travel.agent.util.Paging;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.Resource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 足迹：手工记录 / 自动同步 / 列表与照片（P1-1）。
 *
 * <p>归属只按 {@code user_id}：列表、读写、照片都不依赖行程绑定，删掉行程后足迹仍然可读可改
 * （{@code tripId} 由删行程流程置空）。自动同步的规则在 {@link FootprintItinerarySync}，
 * 这里负责手工 CRUD 与「把一个行程项显式同步成足迹」；两者共用同一份 upsert 实现。
 */
@Service
@RequiredArgsConstructor
public class FootprintService {

    private final FootprintRepository footprintRepository;
    private final FootprintPhotoRepository photoRepository;
    /** 删足迹时解绑日记（正文保留），与删行程的解绑口径对称 */
    private final TravelDiaryRepository travelDiaryRepository;
    private final TripService tripService;
    private final ItineraryItemRepository itineraryItemRepository;
    private final FootprintItinerarySync itinerarySync;
    private final PhotoStore storage;
    private final PhotoQuotaService photoQuotaService;

    /** 足迹照片 + 原图资源（本地文件或对象存储流） */
    public record StoredPhoto(FootprintPhoto photo, Resource resource) {
    }

    /** 分页列表：tripId / city 都是可选过滤，排序固定为到访时间倒序 + id 倒序 */
    public Page<FootprintDtos.FootprintResponse> list(Long userId, Long tripId, String city,
                                                      int offset, int limit) {
        String normalizedCity = trimToNull(city);
        Pageable pageable = Paging.pageable(offset, limit, null);
        Page<Footprint> page;
        if (tripId != null && normalizedCity != null) {
            page = footprintRepository.findByUserIdAndTripIdAndCityNameOrderByVisitedAtDescIdDesc(
                    userId, tripId, normalizedCity, pageable);
        } else if (tripId != null) {
            page = footprintRepository.findByUserIdAndTripIdOrderByVisitedAtDescIdDesc(
                    userId, tripId, pageable);
        } else if (normalizedCity != null) {
            page = footprintRepository.findByUserIdAndCityNameOrderByVisitedAtDescIdDesc(
                    userId, normalizedCity, pageable);
        } else {
            page = footprintRepository.findByUserIdOrderByVisitedAtDescIdDesc(userId, pageable);
        }
        return withPhotoCounts(page);
    }

    public FootprintDtos.FootprintResponse get(Long id, Long userId) {
        Footprint footprint = requireOwned(id, userId);
        return FootprintDtos.FootprintResponse.from(footprint, photoRepository.countByFootprintId(id));
    }

    /** 手工新增：source 固定 manual；visitedAt 缺省视为现在（前端表单总会带，缺省不落 500） */
    @Transactional
    public FootprintDtos.FootprintResponse create(Long userId, FootprintDtos.FootprintRequest request) {
        Footprint footprint = Footprint.builder()
                .userId(userId)
                .tripId(requireOwnedTripId(request.getTripId(), userId))
                .cityName(trimToNull(request.getCityName()))
                .placeName(requirePlaceName(request.getPlaceName()))
                .latitude(request.getLatitude())
                .longitude(request.getLongitude())
                .visitedAt(parseVisitedAt(request.getVisitedAt(), LocalDateTime.now()))
                .note(trimToNull(request.getNote()))
                .source(Footprint.SOURCE_MANUAL)
                .build();
        return FootprintDtos.FootprintResponse.from(footprintRepository.save(footprint), 0);
    }

    /** 只覆盖非 null 字段；tripId 若要改必须是当前用户自己的行程，placeName 传了就不能是空白 */
    @Transactional
    public FootprintDtos.FootprintResponse update(Long id, Long userId,
                                                  FootprintDtos.FootprintRequest request) {
        Footprint footprint = requireOwned(id, userId);
        if (request.getTripId() != null) {
            footprint.setTripId(requireOwnedTripId(request.getTripId(), userId));
        }
        if (request.getCityName() != null) {
            footprint.setCityName(trimToNull(request.getCityName()));
        }
        if (request.getPlaceName() != null) {
            footprint.setPlaceName(requirePlaceName(request.getPlaceName()));
        }
        if (request.getLatitude() != null) {
            footprint.setLatitude(request.getLatitude());
        }
        if (request.getLongitude() != null) {
            footprint.setLongitude(request.getLongitude());
        }
        if (request.getVisitedAt() != null && !request.getVisitedAt().isBlank()) {
            footprint.setVisitedAt(parseVisitedAt(request.getVisitedAt(), footprint.getVisitedAt()));
        }
        if (request.getNote() != null) {
            footprint.setNote(trimToNull(request.getNote()));
        }
        Footprint saved = footprintRepository.save(footprint);
        return FootprintDtos.FootprintResponse.from(saved, photoRepository.countByFootprintId(saved.getId()));
    }

    /**
     * 删除足迹：先删照片元数据再删主体（同一事务），照片文件在提交后删；
     * 挂在该足迹上的日记只解绑、不删除（日记是用户的正文，不能因为删一条足迹就丢）。
     */
    @Transactional
    public void delete(Long id, Long userId) {
        Footprint footprint = requireOwned(id, userId);
        List<String> photoFiles = photoRepository.findByFootprintIdOrderBySortOrderAscIdAsc(id).stream()
                .map(FootprintPhoto::getStoredName)
                .filter(java.util.Objects::nonNull)
                .toList();
        photoRepository.deleteByFootprintId(id);
        travelDiaryRepository.clearFootprintId(id);
        footprintRepository.delete(footprint);
        PhotoFileDeletion.afterCommit(storage, photoFiles);
    }

    /**
     * 把一个行程项显式同步成足迹（行程页「补记」入口）。
     * 归属校验经 item → trip → getOwned，别人的行程项一律 404；没有 visitedAt 视为「现在到访」。
     * 按 {@code (userId, itineraryItemId)} 幂等：重复调用仍只有一条。
     */
    @Transactional
    public FootprintDtos.FootprintResponse createFromItinerary(Long userId, Long itemId) {
        ItineraryItem item = itineraryItemRepository.findById(itemId)
                .orElseThrow(() -> new BusinessException(404, "行程条目不存在或无权访问"));
        Trip trip = tripService.getOwned(item.getTripId(), userId);
        Footprint footprint = itinerarySync.upsertFromItinerary(trip, item);
        return FootprintDtos.FootprintResponse.from(footprint, photoRepository.countByFootprintId(footprint.getId()));
    }

    // ==================== 照片 ====================

    @Transactional
    public FootprintPhoto uploadPhoto(Long footprintId, Long userId, MultipartFile file) {
        Footprint footprint = requireOwned(footprintId, userId);
        PhotoUploadPolicy.Prepared prepared = PhotoUploadPolicy.prepare(file);
        photoQuotaService.assertCanUpload(userId, file.getSize());
        // 与行程照片同序：先写元数据、再落盘；落盘失败清理半成品并回滚事务
        FootprintPhoto photo = photoRepository.save(FootprintPhoto.builder()
                .footprintId(footprint.getId())
                .userId(userId)
                .storedName(prepared.storedName())
                .originalName(file.getOriginalFilename())
                .contentType(prepared.contentType())
                .sizeBytes(file.getSize())
                .sortOrder((int) photoRepository.countByFootprintId(footprint.getId()))
                .build());
        try {
            storage.store(file, prepared.storedName());
        } catch (RuntimeException e) {
            storage.deleteQuietly(prepared.storedName());
            throw e;
        }
        return photo;
    }

    public List<FootprintPhoto> listPhotos(Long footprintId, Long userId) {
        requireOwned(footprintId, userId);
        return photoRepository.findByFootprintIdOrderBySortOrderAscIdAsc(footprintId);
    }

    /** 读取原图：先按 user_id 校验归属，再确认文件还在 */
    public StoredPhoto fileFor(Long photoId, Long userId) {
        FootprintPhoto photo = photoRepository.findByIdAndUserId(photoId, userId)
                .orElseThrow(() -> new BusinessException(404, "照片不存在或无权访问"));
        if (!storage.exists(photo.getStoredName())) {
            throw new BusinessException(404, "照片文件不存在（可能已被清理）");
        }
        return new StoredPhoto(photo, storage.read(photo.getStoredName()));
    }

    @Transactional
    public void deletePhoto(Long photoId, Long userId) {
        FootprintPhoto photo = photoRepository.findByIdAndUserId(photoId, userId)
                .orElseThrow(() -> new BusinessException(404, "照片不存在或无权访问"));
        photoRepository.delete(photo);
        PhotoFileDeletion.afterCommit(storage, List.of(photo.getStoredName()));
    }

    // ==================== 内部 ====================

    private Footprint requireOwned(Long id, Long userId) {
        return footprintRepository.findByIdAndUserId(id, userId)
                .orElseThrow(() -> new BusinessException(404, "足迹不存在或无权访问"));
    }

    /** tripId 可空；非空时必须属于当前用户（与删行程后 tripId 置空的口径一致） */
    private Long requireOwnedTripId(Long tripId, Long userId) {
        return tripId == null ? null : tripService.getOwned(tripId, userId).getId();
    }

    /** 列表页一次性取回本页张数，避免逐条 count */
    private Page<FootprintDtos.FootprintResponse> withPhotoCounts(Page<Footprint> page) {
        List<Long> ids = page.getContent().stream().map(Footprint::getId).toList();
        if (ids.isEmpty()) {
            return page.map(footprint -> FootprintDtos.FootprintResponse.from(footprint, 0));
        }
        Map<Long, Long> counts = photoRepository.countByFootprintIds(ids).stream()
                .collect(Collectors.toMap(FootprintPhotoRepository.FootprintPhotoCount::getFootprintId,
                        FootprintPhotoRepository.FootprintPhotoCount::getTotal));
        return page.map(footprint -> FootprintDtos.FootprintResponse.from(footprint,
                counts.getOrDefault(footprint.getId(), 0L)));
    }

    private static String requirePlaceName(String raw) {
        String name = raw == null ? "" : raw.trim();
        if (name.isEmpty()) {
            throw new BusinessException(400, "地点名称不能为空");
        }
        return name;
    }

    /**
     * 到访时间解析：{@code yyyy-MM-ddTHH:mm:ss} / {@code yyyy-MM-ddTHH:mm} / {@code yyyy-MM-dd}。
     * 只给日期时按当天 00:00（「那天去过」，不猜具体时刻）；解析失败 400，缺省用 fallback。
     */
    static LocalDateTime parseVisitedAt(String raw, LocalDateTime fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String text = raw.trim().replace(' ', 'T');
        try {
            return LocalDateTime.parse(text);
        } catch (DateTimeParseException ignored) {
            // 不是「日期+时刻」，继续尝试纯日期；两种都失败才报 400
        }
        try {
            return LocalDate.parse(text).atStartOfDay();
        } catch (DateTimeParseException e) {
            throw new BusinessException(400, "到访时间格式需为 yyyy-MM-ddTHH:mm:ss 或 yyyy-MM-dd");
        }
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}