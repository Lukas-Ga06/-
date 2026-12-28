package com.travel.agent.repository;

import com.travel.agent.entity.PlanningRequest;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface PlanningRequestRepository extends JpaRepository<PlanningRequest, Long> {
    Optional<PlanningRequest> findByUserIdAndKindAndRequestId(Long userId, String kind, String requestId);

    @Modifying
    @Transactional
    @Query("update PlanningRequest r set r.status=:status, r.previewId=:preview, r.runId=:run, r.planId=:plan "
            + "where r.id=:id and r.status='PROCESSING'")
    int finish(Long id, String status, String preview, String run, String plan);

    List<PlanningRequest> findTop100ByExpiresAtBeforeOrderByExpiresAt(LocalDateTime now);
}
