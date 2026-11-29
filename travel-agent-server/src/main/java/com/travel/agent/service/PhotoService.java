package com.travel.agent.service;

import com.travel.agent.entity.Trip;
import com.travel.agent.entity.TripPhoto;
import com.travel.agent.exception.BusinessException;
import com.travel.agent.repository.TripPhotoRepository;
import com.travel.agent.repository.TripPlaceRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * 行程照片：本地磁盘存储（默认 data/photos，可用 travel.photos.dir 覆盖）。
 * 库里只存元数据，原始文件名不外露；读取/删除都要先校验行程归属。
 *
 * <p>图片校验（白名单 / 10MB / 文件头）与用户总容量口径分别下沉到
 * {@link PhotoUploadPolicy} 与 {@link PhotoQuotaService}，与足迹/日记照片共用同一套规则。
 */
@Service
public class PhotoService {

    private final TripPhotoRepository repository;
    private final TripService tripService;
    /** V33：照片可挂到行程地点上；写入时校验地点属于该行程 */
    private final TripPlaceRepository tripPlaceRepository;
    private final PhotoStore storage;
    private final PhotoQuotaService photoQuotaService;
    private final int maxPhotosPerTrip;

    public PhotoService(TripPhotoRepository repository,
                        TripService tripService,
                        TripPlaceRepository tripPlaceRepository,
                        PhotoStore storage,
                        PhotoQuotaService photoQuotaService,
                        @Value("${travel.photos.max-per-trip:200}") int maxPhotosPerTrip) {
        this.repository = repository;
        this.tripService = tripService;
        this.tripPlaceRepository = tripPlaceRepository;
        this.storage = storage;
        this.photoQuotaService = photoQuotaService;
        this.maxPhotosPerTrip = maxPhotosPerTrip;
    }

    /** 照片 + 原图资源（本地文件或对象存储流） */
    public record StoredPhoto(TripPhoto photo, org.springframework.core.io.Resource resource) {}

    @Transactional
    public TripPhoto upload(Long tripId, Long userId, MultipartFile file) {
        return upload(tripId, userId, file, TripPhoto.KIND_PHOTO, null);
    }

    /**
     * 上传照片并标记用途（V32）：{@code kind=INVOICE} 的图片会被发票报销流程取用。
     *
     * <p>用途与文件本身同等校验：非法值直接 400，不落库、不落盘——
     * 用途是报销流程的判据，脏值会让「取最新一张发票」取到不相干的图。
     */
    @Transactional
    public TripPhoto upload(Long tripId, Long userId, MultipartFile file, String kind) {
        return upload(tripId, userId, file, kind, null);
    }

    /**
     * 上传照片并可选关联地点（V33）：{@code placeId} 非空时必须属于同一行程，否则 404。
     * 保留无 placeId 的重载，既有调用方与测试不需要改签名。
     */
    @Transactional
    public TripPhoto upload(Long tripId, Long userId, MultipartFile file, String kind, Long placeId) {
        String resolvedKind = normalizeKind(kind);
        Trip trip = tripService.getOwned(tripId, userId);
        Long resolvedPlaceId = placeId == null ? null
                : tripPlaceRepository.findByIdAndTripId(placeId, trip.getId())
                        .orElseThrow(() -> new BusinessException(404, "地点不存在或不属于该行程"))
                        .getId();
        PhotoUploadPolicy.Prepared prepared = PhotoUploadPolicy.prepare(file);
        if (repository.countByTripId(trip.getId()) >= maxPhotosPerTrip) {
            throw new BusinessException(400, "该行程照片已达上限（" + maxPhotosPerTrip + " 张），请先清理一些");
        }
        photoQuotaService.assertCanUpload(userId, file.getSize());

        // 先写元数据、再落盘：先落盘的话，插入失败会留下永远回收不到的孤儿文件；
        // 落盘失败则抛出异常回滚事务，并清理可能写了一半的文件。
        TripPhoto photo = repository.save(TripPhoto.builder()
                .tripId(trip.getId())
                .userId(userId)
                .storedName(prepared.storedName())
                .originalName(file.getOriginalFilename())
                .contentType(prepared.contentType())
                .sizeBytes(file.getSize())
                .kind(resolvedKind)
                .tripPlaceId(resolvedPlaceId)
                .build());
        try {
            storage.store(file, prepared.storedName());
        } catch (RuntimeException e) {
            storage.deleteQuietly(prepared.storedName());
            throw e;
        }
        return photo;
    }

    public List<TripPhoto> list(Long tripId, Long userId) {
        tripService.getOwned(tripId, userId);
        return repository.findByTripIdOrderByCreatedAtDesc(tripId);
    }

    /**
     * 该用户最新一张发票照片（V32）。没有上传过返回空——调用方必须如实说「没有发票照片」，
     * 不能退化成「取任意一张照片去识别」。
     */
    public Optional<TripPhoto> latestInvoice(Long userId) {
        return repository.findFirstByUserIdAndKindOrderByIdDesc(userId, TripPhoto.KIND_INVOICE);
    }

    /** 读取原图（先校验归属，再校验文件是否还在） */
    public StoredPhoto fileFor(Long photoId, Long userId) {
        return resolve(photoId, userId);
    }

    @Transactional
    public void delete(Long photoId, Long userId) {
        StoredPhoto stored = resolve(photoId, userId);
        repository.delete(stored.photo());
        storage.deleteQuietly(stored.photo().getStoredName());
    }

    private StoredPhoto resolve(Long photoId, Long userId) {
        TripPhoto photo = repository.findById(photoId)
                .orElseThrow(() -> new BusinessException(404, "照片不存在"));
        tripService.getOwned(photo.getTripId(), userId);
        if (!storage.exists(photo.getStoredName())) {
            throw new BusinessException(404, "照片文件不存在（可能已被清理）");
        }
        return new StoredPhoto(photo, storage.read(photo.getStoredName()));
    }

    /**
     * 用途归一化：null/空白视为 PHOTO（老客户端不带 kind）；只接受 PHOTO / INVOICE。
     *
     * <p>大小写不敏感地归一成大写常量，避免 "invoice" 这类写法在库里留下第二套取值，
     * 让「按 kind 取最新一张」的查询时灵时不灵。
     */
    private static String normalizeKind(String kind) {
        if (kind == null || kind.isBlank()) {
            return TripPhoto.KIND_PHOTO;
        }
        String upper = kind.trim().toUpperCase(Locale.ROOT);
        if (!TripPhoto.KIND_PHOTO.equals(upper) && !TripPhoto.KIND_INVOICE.equals(upper)) {
            throw new BusinessException(400, "不支持的图片用途");
        }
        return upper;
    }
}
