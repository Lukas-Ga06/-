package com.travel.agent.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Entity
@Table(name = "planning_request", uniqueConstraints = @UniqueConstraint(name = "uk_planning_request",
        columnNames = {"user_id", "kind", "request_id"}))
@Getter
@Setter
public class PlanningRequest {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "user_id", nullable = false)
    private Long userId;
    @Column(length = 16, nullable = false)
    private String kind;
    @Column(name = "request_id", length = 64, nullable = false)
    private String requestId;
    @Column(name = "input_hash", length = 64, nullable = false)
    private String inputHash;
    @Column(length = 16, nullable = false)
    private String status;
    @Column(name = "preview_id", length = 36)
    private String previewId;
    @Column(name = "run_id", length = 64)
    private String runId;
    @Column(name = "plan_id", length = 64)
    private String planId;
    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;
    @Column(name = "expires_at", nullable = false)
    private LocalDateTime expiresAt;
}
