package com.travel.agent.service;

import com.travel.agent.dto.DiaryDtos;
import com.travel.agent.entity.TravelDiary;
import com.travel.agent.entity.TravelDiaryPhoto;
import com.travel.agent.exception.BusinessException;
import com.travel.agent.repository.FootprintRepository;
import com.travel.agent.repository.TravelDiaryPhotoRepository;
import com.travel.agent.repository.TravelDiaryRepository;
import com.travel.agent.util.Dates;
import com.travel.agent.util.Paging;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.Resource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 旅行日记：按日期的正文 + 照片墙（P1-1）。
 *
 * <p>归属只按 {@code user_id}；{@code tripId} / {@code footprintId} 都是可选逻辑外键，
 * 给出来时必须属于当前用户（行程走 {@link TripService#getOwned}，足迹按
 * {@link FootprintRepository#findByIdAndUserId}）。删行程 / 删足迹只会把关联列置空，
 * 日记正文永远保留——它是用户写的内容，不属于任何行程的生命周期。
 */
@Service
@RequiredArgsConstructor
public class TravelDiaryService {

    private final TravelDiaryRepository diaryRepository;
    private final TravelDiaryPhotoRepository photoRepository;
    private final TripService tripService;
    private final FootprintRepository footprintRepository;
    private final PhotoStore storage;
    private final PhotoQuotaService photoQuotaService;

    /** 日记照片 + 原图资源（本地文件或对象存储流） */
    public record StoredPhoto(TravelDiaryPhoto photo, Resource resource) {
    }

    /** 分页列表：tripId / footprintId 都是可选过滤，排序固定为内容日期倒序 + id 倒序 */
    public Page<DiaryDtos.TravelDiaryResponse> list(Long userId, Long tripId, Long footprintId,
                                                    int offset, int limit) {
        Pageable pageable = Paging.pageable(offset, limit, null);
        Page<TravelDiary> page;
        if (tripId != null && footprintId != null) {
            page = diaryRepository.findByUserIdAndTripIdAndFootprintIdOrderByDiaryDateDescIdDesc(
                    userId, tripId, footprintId, pageable);
        } else if (tripId != null) {
            page = diaryRepository.findByUserIdAndTripIdOrderByDiaryDateDescIdDesc(userId, tripId, pageable);
        } else if (footprintId != null) {
            page = diaryRepository.findByUserIdAndFootprintIdOrderByDiaryDateDescIdDesc(
                    userId, footprintId, pageable);
        } else {
            page = diaryRepository.findByUserIdOrderByDiaryDateDescIdDesc(userId, pageable);
        }
        return withPhotoCounts(page);
    }

    @Transactional
    public DiaryDtos.TravelDiaryResponse create(Long userId, DiaryDtos.TravelDiaryRequest request) {
        TravelDiary diary = TravelDiary.builder()
                .userId(userId)
                .tripId(requireOwnedTripId(request.getTripId(), userId))
                .footprintId(requireOwnedFootprintId(request.getFootprintId(), userId))
                .diaryDate(requireDiaryDate(request.getDiaryDate()))
                .content(requireContent(request.getContent()))
                .build();
        return DiaryDtos.TravelDiaryResponse.from(diaryRepository.save(diary), 0);
    }

    /** 只覆盖非 null 字段；改 tripId / footprintId 时重新校验归属 */
    @Transactional
    public DiaryDtos.TravelDiaryResponse update(Long id, Long userId, DiaryDtos.TravelDiaryRequest request) {
        TravelDiary diary = requireOwned(id, userId);
        if (request.getTripId() != null) {
            diary.setTripId(requireOwnedTripId(request.getTripId(), userId));
        }
        if (request.getFootprintId() != null) {
            diary.setFootprintId(requireOwnedFootprintId(request.getFootprintId(), userId));
        }
        if (request.getDiaryDate() != null && !request.getDiaryDate().isBlank()) {
            diary.setDiaryDate(requireDiaryDate(request.getDiaryDate()));
        }
        if (request.getContent() != null) {
            diary.setContent(requireContent(request.getContent()));
        }
        TravelDiary saved = diaryRepository.save(diary);
        return DiaryDtos.TravelDiaryResponse.from(saved, photoRepository.countByDiaryId(saved.getId()));
    }

    /** 删除日记与照片元数据（同一事务）；照片文件在提交后删 */
    @Transactional
    public void delete(Long id, Long userId) {
        TravelDiary diary = requireOwned(id, userId);
        List<String> photoFiles = photoRepository.findByDiaryIdOrderBySortOrderAscIdAsc(id).stream()
                .map(TravelDiaryPhoto::getStoredName)
                .filter(java.util.Objects::nonNull)
                .toList();
        photoRepository.deleteByDiaryId(id);
        diaryRepository.delete(diary);
        PhotoFileDeletion.afterCommit(storage, photoFiles);
    }

    // ==================== 照片 ====================

    @Transactional
    public TravelDiaryPhoto uploadPhoto(Long diaryId, Long userId, MultipartFile file) {
        TravelDiary diary = requireOwned(diaryId, userId);
        PhotoUploadPolicy.Prepared prepared = PhotoUploadPolicy.prepare(file);
        photoQuotaService.assertCanUpload(userId, file.getSize());
        TravelDiaryPhoto photo = photoRepository.save(TravelDiaryPhoto.builder()
                .diaryId(diary.getId())
                .userId(userId)
                .storedName(prepared.storedName())
                .originalName(file.getOriginalFilename())
                .contentType(prepared.contentType())
                .sizeBytes(file.getSize())
                .sortOrder((int) photoRepository.countByDiaryId(diary.getId()))
                .build());
        try {
            storage.store(file, prepared.storedName());
        } catch (RuntimeException e) {
            storage.deleteQuietly(prepared.storedName());
            throw e;
        }
        return photo;
    }

    public List<TravelDiaryPhoto> listPhotos(Long diaryId, Long userId) {
        requireOwned(diaryId, userId);
        return photoRepository.findByDiaryIdOrderBySortOrderAscIdAsc(diaryId);
    }

    /** 读取原图：先按 user_id 校验归属，再确认文件还在 */
    public StoredPhoto fileFor(Long photoId, Long userId) {
        TravelDiaryPhoto photo = photoRepository.findByIdAndUserId(photoId, userId)
                .orElseThrow(() -> new BusinessException(404, "照片不存在或无权访问"));
        if (!storage.exists(photo.getStoredName())) {
            throw new BusinessException(404, "照片文件不存在（可能已被清理）");
        }
        return new StoredPhoto(photo, storage.read(photo.getStoredName()));
    }

    @Transactional
    public void deletePhoto(Long photoId, Long userId) {
        TravelDiaryPhoto photo = photoRepository.findByIdAndUserId(photoId, userId)
                .orElseThrow(() -> new BusinessException(404, "照片不存在或无权访问"));
        photoRepository.delete(photo);
        PhotoFileDeletion.afterCommit(storage, List.of(photo.getStoredName()));
    }

    // ==================== 内部 ====================

    private TravelDiary requireOwned(Long id, Long userId) {
        return diaryRepository.findByIdAndUserId(id, userId)
                .orElseThrow(() -> new BusinessException(404, "日记不存在或无权访问"));
    }

    private Long requireOwnedTripId(Long tripId, Long userId) {
        return tripId == null ? null : tripService.getOwned(tripId, userId).getId();
    }

    private Long requireOwnedFootprintId(Long footprintId, Long userId) {
        if (footprintId == null) {
            return null;
        }
        return footprintRepository.findByIdAndUserId(footprintId, userId)
                .orElseThrow(() -> new BusinessException(404, "足迹不存在或无权访问"))
                .getId();
    }

    private static LocalDate requireDiaryDate(String raw) {
        LocalDate date = Dates.parseDate(raw, "日记日期");
        if (date == null) {
            throw new BusinessException(400, "日记日期不能为空");
        }
        return date;
    }

    private static String requireContent(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new BusinessException(400, "日记内容不能为空");
        }
        return raw;
    }

    /** 列表页一次性取回本页张数，避免逐条 count */
    private Page<DiaryDtos.TravelDiaryResponse> withPhotoCounts(Page<TravelDiary> page) {
        List<Long> ids = page.getContent().stream().map(TravelDiary::getId).toList();
        if (ids.isEmpty()) {
            return page.map(diary -> DiaryDtos.TravelDiaryResponse.from(diary, 0));
        }
        Map<Long, Long> counts = photoRepository.countByDiaryIds(ids).stream()
                .collect(Collectors.toMap(TravelDiaryPhotoRepository.TravelDiaryPhotoCount::getDiaryId,
                        TravelDiaryPhotoRepository.TravelDiaryPhotoCount::getTotal));
        return page.map(diary -> DiaryDtos.TravelDiaryResponse.from(diary,
                counts.getOrDefault(diary.getId(), 0L)));
    }
}