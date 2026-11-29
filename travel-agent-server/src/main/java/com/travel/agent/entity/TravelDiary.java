package com.travel.agent.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 旅行日记（P1-1）：按日期记录的正文，可选挂行程或某个足迹。
 *
 * <p>三种归属都可空且互相独立（不强制「挂足迹就必须挂同一行程」）：日记是用户自由书写的回顾，
 * 服务端只校验归属（trip 属于当前用户、footprint 属于当前用户），不替用户推断关联关系。
 * {@code diaryDate} 是内容日期而不是创建时间，列表按它倒序。
 */
@Entity
@Table(name = "travel_diary", indexes = {
        @Index(name = "idx_travel_diary_user_date", columnList = "user_id, diary_date"),
        @Index(name = "idx_travel_diary_trip", columnList = "trip_id"),
        @Index(name = "idx_travel_diary_footprint", columnList = "footprint_id")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TravelDiary {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    /** 关联行程（可空）：删行程只把该列置空，日记正文保留 */
    @Column(name = "trip_id")
    private Long tripId;

    /** 关联足迹（可空）：删足迹时由服务端置空，日记保留 */
    @Column(name = "footprint_id")
    private Long footprintId;

    /** 内容日期（yyyy-MM-dd）；列表按它倒序，不是创建时间 */
    @Column(name = "diary_date", nullable = false)
    private LocalDate diaryDate;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String content;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @PrePersist
    public void prePersist() {
        if (createdAt == null) {
            createdAt = LocalDateTime.now();
        }
    }
}