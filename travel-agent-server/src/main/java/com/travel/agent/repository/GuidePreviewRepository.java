package com.travel.agent.repository;

import com.travel.agent.entity.GuidePreview;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface GuidePreviewRepository extends JpaRepository<GuidePreview, String> {
    Optional<GuidePreview> findByPreviewIdAndUserId(String previewId, Long userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<GuidePreview> findLockedByPreviewIdAndUserId(String previewId, Long userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    List<GuidePreview> findTop100ByExpiresAtBeforeOrderByExpiresAt(LocalDateTime now);
}
