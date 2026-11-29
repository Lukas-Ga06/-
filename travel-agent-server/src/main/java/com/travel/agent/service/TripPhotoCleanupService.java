package com.travel.agent.service;

import com.travel.agent.entity.TripPhoto;
import com.travel.agent.repository.TripPhotoRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Objects;

/**
 * 删行程时的照片清理（元数据 + 磁盘/对象存储文件）。
 *
 * <p>拆成独立协作类是为了让 {@link TripCascadeService} 的构造依赖保持在红线内（≤12），
 * 同时把「文件删除必须在事务提交后」这条不可回滚语义集中在一处：先查文件名 → 删元数据，
 * 提交后再删文件（见 {@link PhotoFileDeletion}）。顺序不能反：元数据删了文件就再也找不回来。
 */
@Service
@RequiredArgsConstructor
public class TripPhotoCleanupService {

    private final TripPhotoRepository tripPhotoRepository;
    private final PhotoStore photoStorage;

    /** 删除该行程全部照片元数据，并在事务提交后删除对应文件 */
    @Transactional
    public void deleteTripPhotos(Long tripId) {
        List<String> storedNames = tripPhotoRepository.findByTripIdOrderByCreatedAtDesc(tripId).stream()
                .map(TripPhoto::getStoredName)
                .filter(Objects::nonNull)
                .toList();
        tripPhotoRepository.deleteByTripId(tripId);
        PhotoFileDeletion.afterCommit(photoStorage, storedNames);
    }
}