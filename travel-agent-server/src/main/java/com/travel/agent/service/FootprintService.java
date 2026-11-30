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
import com.travel.agent.util.PhotoImages;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.Resource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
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

    /** 足迹照片 + 原图/缩略图资源（本地文件或对象存储流）；contentType 随变体变化 */
    public record StoredPhoto(FootprintPhoto photo, Resource resource, String contentType) {
    }

    /** 单条足迹的照片张数上限（产品口径：9 张，够一次旅行的精选；超出由用户先删再传） */
    public static final int MAX_PHOTOS = 9;

    /** 照片读取支持的版本：orig = 原图（默认），thumb = 缩略图 */
    private static final String VARIANT_ORIGINAL = "orig";
    private static final String VARIANT_THUMB = "thumb";

    /** 关键词 LIKE 的转义符：用户输入的 % / _ 按字面匹配，不当通配符 */
    private static final char LIKE_ESCAPE = '\\';

    /** 年份筛选的合理区间；越界按空结果处理（见 {@link #filter}） */
    private static final int MIN_YEAR = 1000;
    private static final int MAX_YEAR = 9999;

    /**
     * 分页列表：tripId / city / year / province / keyword 都是可选过滤，排序固定为到访时间倒序 + id 倒序。
     *
     * <p>{@code year} 按到访年份筛选；{@code province} 按省级行政区全称等值匹配（与 city 同口径，
     * 空白忽略）；{@code keyword} 对地点名 / 城市 / 备注做包含匹配
     * （大小写不敏感，{@code %} 与 {@code _} 按字面匹配，不当通配符）。
     */
    public Page<FootprintDtos.FootprintResponse> list(Long userId, Long tripId, String city,
                                                      Integer year, String province, String keyword,
                                                      int offset, int limit) {
        Pageable pageable = Paging.pageable(offset, limit,
                Sort.by(Sort.Order.desc("visitedAt"), Sort.Order.desc("id")));
        Page<Footprint> page = footprintRepository.findAll(
                filter(userId, tripId, trimToNull(city), year, trimToNull(province), trimToNull(keyword)),
                pageable);
        return withPhotoCounts(page);
    }

    /** 年度足迹计数：只返回有数据的年份、年份倒序（年度回看的轴刻度） */
    public List<FootprintDtos.FootprintYearCount> years(Long userId) {
        return footprintRepository.countByYear(userId).stream()
                .map(row -> FootprintDtos.FootprintYearCount.builder()
                        .year(row.getYear())
                        .count(row.getTotal())
                        .build())
                .toList();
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
                .province(requireProvince(request.getProvince()))
                .district(trimToNull(request.getDistrict()))
                .stayDays(request.getStayDays())
                .companions(request.getCompanions())
                .transportMode(requireTransportMode(request.getTransportMode()))
                .perCapitaCost(request.getPerCapitaCost())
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
        // 扩展字段：字符串传空串/空白 = 清空；数值非 null 才覆盖（companions=0 是「独自出行」，必须写入）
        if (request.getProvince() != null) {
            footprint.setProvince(requireProvince(request.getProvince()));
        }
        if (request.getDistrict() != null) {
            footprint.setDistrict(trimToNull(request.getDistrict()));
        }
        if (request.getStayDays() != null) {
            footprint.setStayDays(request.getStayDays());
        }
        if (request.getCompanions() != null) {
            footprint.setCompanions(request.getCompanions());
        }
        if (request.getTransportMode() != null) {
            footprint.setTransportMode(requireTransportMode(request.getTransportMode()));
        }
        if (request.getPerCapitaCost() != null) {
            footprint.setPerCapitaCost(request.getPerCapitaCost());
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
                .filter(photo -> photo.getStoredName() != null)
                .flatMap(photo -> photoFiles(photo).stream())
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

    /**
     * 上传照片：张数上限 → 类型/大小校验 → 配额 → 压缩 + 缩略图 → 先元数据后落盘。
     *
     * <p>{@code size_bytes} 记落盘后的原图字节数（重编码只会更小），缩略图不计配额；
     * 落盘失败时两份文件一起清掉，避免留下回收不到的孤儿对象。
     */
    @Transactional
    public FootprintPhoto uploadPhoto(Long footprintId, Long userId, MultipartFile file) {
        Footprint footprint = requireOwned(footprintId, userId);
        PhotoUploadPolicy.Prepared prepared = PhotoUploadPolicy.prepare(file);
        if (photoRepository.countByFootprintId(footprint.getId()) >= MAX_PHOTOS) {
            throw new BusinessException(400, "每条足迹最多 " + MAX_PHOTOS + " 张照片，请先删除一些");
        }
        byte[] source;
        try {
            source = file.getBytes();
        } catch (IOException e) {
            throw new BusinessException(400, "无法读取上传文件，请重试");
        }
        // 配额按上传字节判断（生成物只会更小，不会突破配额），缩略图不单独计费
        photoQuotaService.assertCanUpload(userId, file.getSize());
        PhotoImages.Processed processed = PhotoImages.process(source, prepared.contentType());
        String thumbName = PhotoImages.thumbnailName(prepared.storedName());
        // 与行程照片同序：先写元数据、再落盘；落盘失败清理半成品并回滚事务
        FootprintPhoto photo = photoRepository.save(FootprintPhoto.builder()
                .footprintId(footprint.getId())
                .userId(userId)
                .storedName(prepared.storedName())
                .originalName(file.getOriginalFilename())
                .contentType(prepared.contentType())
                .sizeBytes((long) processed.originalBytes().length)
                .sortOrder((int) photoRepository.countByFootprintId(footprint.getId()))
                .build());
        try {
            storage.store(processed.originalBytes(), prepared.storedName(), prepared.contentType());
            if (processed.thumbnailBytes() != null) {
                storage.store(processed.thumbnailBytes(), thumbName, PhotoImages.THUMBNAIL_CONTENT_TYPE);
            }
        } catch (RuntimeException e) {
            storage.deleteQuietly(prepared.storedName());
            storage.deleteQuietly(thumbName);
            throw e;
        }
        return photo;
    }

    public List<FootprintPhoto> listPhotos(Long footprintId, Long userId) {
        requireOwned(footprintId, userId);
        return photoRepository.findByFootprintIdOrderBySortOrderAscIdAsc(footprintId);
    }

    /**
     * 读取照片：先按 user_id 校验归属与文件存在，再按 {@code variant} 取原图或缩略图。
     * 缩略图对象缺失时从原图懒生成并回写（存量照片不需要一次性补偿脚本）；
     * 原图不可解码（HEIC / 损坏文件）时回退原图，不制造 404。
     */
    public StoredPhoto fileFor(Long photoId, Long userId, String variant) {
        FootprintPhoto photo = photoRepository.findByIdAndUserId(photoId, userId)
                .orElseThrow(() -> new BusinessException(404, "照片不存在或无权访问"));
        if (!storage.exists(photo.getStoredName())) {
            throw new BusinessException(404, "照片文件不存在（可能已被清理）");
        }
        String name = resolveVariantName(photo, variant);
        String contentType = PhotoImages.thumbnailName(photo.getStoredName()).equals(name)
                ? PhotoImages.THUMBNAIL_CONTENT_TYPE
                : photo.getContentType();
        return new StoredPhoto(photo, storage.read(name), contentType);
    }

    @Transactional
    public void deletePhoto(Long photoId, Long userId) {
        FootprintPhoto photo = photoRepository.findByIdAndUserId(photoId, userId)
                .orElseThrow(() -> new BusinessException(404, "照片不存在或无权访问"));
        photoRepository.delete(photo);
        PhotoFileDeletion.afterCommit(storage, photoFiles(photo));
    }

    // ==================== 内部 ====================

    private Footprint requireOwned(Long id, Long userId) {
        return footprintRepository.findByIdAndUserId(id, userId)
                .orElseThrow(() -> new BusinessException(404, "足迹不存在或无权访问"));
    }

    /** 变体归一：空/缺省按原图；只接受 orig / thumb，其它值 400 */
    private String resolveVariantName(FootprintPhoto photo, String variant) {
        String normalized = variant == null || variant.isBlank() ? VARIANT_ORIGINAL : variant.trim();
        return switch (normalized) {
            case VARIANT_ORIGINAL -> photo.getStoredName();
            case VARIANT_THUMB -> ensureThumbnail(photo);
            default -> throw new BusinessException(400, "不支持的图片版本，仅支持 orig 或 thumb");
        };
    }

    /** 缩略图懒生成：对象在就直接用；原图不可解码则退回原图（浏览降级，不是错误） */
    private String ensureThumbnail(FootprintPhoto photo) {
        String thumbName = PhotoImages.thumbnailName(photo.getStoredName());
        if (storage.exists(thumbName)) {
            return thumbName;
        }
        byte[] generated = PhotoImages.thumbnail(readBytes(photo.getStoredName()));
        if (generated == null) {
            return photo.getStoredName();
        }
        storage.store(generated, thumbName, PhotoImages.THUMBNAIL_CONTENT_TYPE);
        return thumbName;
    }

    private byte[] readBytes(String storedName) {
        try (InputStream in = storage.read(storedName).getInputStream()) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new BusinessException(500, "照片读取失败，请重试");
        }
    }

    /** 一张照片对应的全部存储对象：原图 + 缩略图（删除时两份都要清） */
    private static List<String> photoFiles(FootprintPhoto photo) {
        return List.of(photo.getStoredName(), PhotoImages.thumbnailName(photo.getStoredName()));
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

    /**
     * 列表过滤条件：只拼调用方真正传了的条件，全部 AND；userId 恒定。
     *
     * <p>关键词匹配用小写比较（跨 H2/MySQL 行为一致；中文不受影响），并转义 {@code %} / {@code _}，
     * 否则用户搜「100%」会变成全表匹配。年份越界（&lt;1000 或 &gt;9999）视为没有任何命中，
     * 不抛错——筛选参数错写不该把列表打成 500，也不新增错误码。province 是等值匹配（34 个全称之一
     * 才可能有命中），空白串在调用方已归成 null，与 city 同口径。
     */
    private static Specification<Footprint> filter(Long userId, Long tripId, String city,
                                                   Integer year, String province, String keyword) {
        String like = keyword == null ? null
                : "%" + escapeLike(keyword.toLowerCase(Locale.ROOT)) + "%";
        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.equal(root.get("userId"), userId));
            if (tripId != null) {
                predicates.add(cb.equal(root.get("tripId"), tripId));
            }
            if (city != null) {
                predicates.add(cb.equal(root.get("cityName"), city));
            }
            if (province != null) {
                predicates.add(cb.equal(root.get("province"), province));
            }
            if (year != null) {
                if (year < MIN_YEAR || year > MAX_YEAR) {
                    predicates.add(cb.disjunction());
                } else {
                    Path<LocalDateTime> visitedAt = root.get("visitedAt");
                    predicates.add(cb.greaterThanOrEqualTo(visitedAt, LocalDateTime.of(year, 1, 1, 0, 0)));
                    predicates.add(cb.lessThan(visitedAt, LocalDateTime.of(year + 1, 1, 1, 0, 0)));
                }
            }
            if (like != null) {
                predicates.add(cb.or(
                        cb.like(cb.lower(root.<String>get("placeName")), like, LIKE_ESCAPE),
                        cb.like(cb.lower(root.<String>get("cityName")), like, LIKE_ESCAPE),
                        cb.like(cb.lower(root.<String>get("note")), like, LIKE_ESCAPE)));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
    }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private static String requirePlaceName(String raw) {
        String name = raw == null ? "" : raw.trim();
        if (name.isEmpty()) {
            throw new BusinessException(400, "地点名称不能为空");
        }
        return name;
    }

    /** province 只收 34 个省级行政区全称；空白串视为未填（清空），不做模糊匹配 */
    private static String requireProvince(String raw) {
        String province = trimToNull(raw);
        if (province == null) {
            return null;
        }
        if (!Footprint.PROVINCES.contains(province)) {
            throw new BusinessException(400, "省份必须是 34 个省级行政区全称之一");
        }
        return province;
    }

    /** transportMode 只收 {@link Footprint#TRANSPORT_MODES} 里的英文 key；空白串视为未填 */
    private static String requireTransportMode(String raw) {
        String mode = trimToNull(raw);
        if (mode == null) {
            return null;
        }
        if (!Footprint.TRANSPORT_MODES.contains(mode)) {
            throw new BusinessException(400, "交通方式必须是 flight/train/drive/bus/ship/walk/other 之一");
        }
        return mode;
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