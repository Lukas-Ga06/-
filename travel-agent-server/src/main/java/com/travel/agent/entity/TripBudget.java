package com.travel.agent.entity;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 行程分类预算（V34）：一个行程的某个记账分类最多一行。
 *
 * <p>总额仍是 {@code trip.budget}，本表只存分类上限；分类口径与
 * {@link Expense} 的 CAT_* 常量一致，由 Service 层校验。
 */
@Entity
@Table(name = "trip_budget", indexes = {
        @Index(name = "uk_trip_budget_category", columnList = "trip_id, category", unique = true),
        @Index(name = "idx_trip_budget_trip", columnList = "trip_id")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TripBudget {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "trip_id", nullable = false)
    private Long tripId;

    @Column(length = 30, nullable = false)
    private String category;

    @Column(precision = 10, scale = 2, nullable = false)
    private BigDecimal amount;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @PrePersist
    public void prePersist() {
        LocalDateTime now = LocalDateTime.now();
        if (createdAt == null) {
            createdAt = now;
        }
        updatedAt = now;
    }

    @PreUpdate
    public void preUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
