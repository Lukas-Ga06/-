package com.travel.agent.service;

import com.travel.agent.repository.FootprintPhotoRepository;
import com.travel.agent.repository.TravelDiaryPhotoRepository;
import com.travel.agent.repository.TripPhotoRepository;
import com.travel.agent.exception.BusinessException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 单用户照片容量配额：{@code trip_photo} / {@code footprint_photo} / {@code travel_diary_photo}
 * 三张表的 {@code size_bytes} 之和共享同一个上限（{@code travel.photos.max-bytes-per-user}，
 * 默认 500MB）。
 *
 * <p>口径只在这里算一次：三个上传入口（行程照片 / 足迹照片 / 日记照片）都走
 * {@link #assertCanUpload(Long, long)}，避免某个入口单独统计自己的表而出现「单看不超、加起来超」。
 * 单行程张数上限（{@code travel.photos.max-per-trip}）仍由 {@link PhotoService} 自己判断——
 * 那是行程维度而不是用户维度；足迹的 9 张上限同理在 {@code FootprintService}。
 *
 * <p>缩略图（{@code thumb_} 前缀对象）不单独计入：{@code size_bytes} 记的是落盘原图字节数，
 * 压缩后的原图按实际大小计，缩略图是派生物、可在缺失时重新生成。
 */
@Service
public class PhotoQuotaService {

    private final TripPhotoRepository tripPhotoRepository;
    private final FootprintPhotoRepository footprintPhotoRepository;
    private final TravelDiaryPhotoRepository travelDiaryPhotoRepository;
    private final long maxBytesPerUser;

    public PhotoQuotaService(TripPhotoRepository tripPhotoRepository,
                             FootprintPhotoRepository footprintPhotoRepository,
                             TravelDiaryPhotoRepository travelDiaryPhotoRepository,
                             @Value("${travel.photos.max-bytes-per-user:524288000}") long maxBytesPerUser) {
        this.tripPhotoRepository = tripPhotoRepository;
        this.footprintPhotoRepository = footprintPhotoRepository;
        this.travelDiaryPhotoRepository = travelDiaryPhotoRepository;
        this.maxBytesPerUser = maxBytesPerUser;
    }

    /** 该用户三张照片表合计已占用的字节数 */
    public long totalBytesOfUser(Long userId) {
        return tripPhotoRepository.totalBytesOfUser(userId)
                + footprintPhotoRepository.totalBytesOfUser(userId)
                + travelDiaryPhotoRepository.totalBytesOfUser(userId);
    }

    /** 再传 fileSize 字节会不会超出用户总容量；超了抛 400，不落库不落盘 */
    public void assertCanUpload(Long userId, long fileSize) {
        if (totalBytesOfUser(userId) + fileSize > maxBytesPerUser) {
            throw new BusinessException(400, "照片存储空间已满（上限 "
                    + (maxBytesPerUser / 1024 / 1024) + "MB），请先删除一些照片");
        }
    }
}