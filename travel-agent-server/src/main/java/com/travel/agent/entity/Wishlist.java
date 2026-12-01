package com.travel.agent.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 心愿单：用户私有的「想去哪里」（V40）。
 *
 * <p>状态机只有一步：{@link #STATUS_PENDING} → {@link #STATUS_FULFILLED} 或
 * {@link #STATUS_ARCHIVED}。{@code fulfill} 在同一个事务里生成一条手工足迹并回写
 * {@code footprintId}，因此「生成足迹」即完成；删除生成的那条足迹只把本列置空，
 * 心愿单本身保留（见 {@code FootprintService.delete}）。
 *
 * <p>{@code footprintId} 是可空逻辑外键：不建数据库外键，删足迹时的置空由 Service 层显式完成。
 */
@Entity
@Table(name = "wishlist", indexes = {
        @Index(name = "idx_wishlist_user_status", columnList = "user_id, status"),
        @Index(name = "idx_wishlist_footprint", columnList = "footprint_id")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Wishlist {

    /** 待实现：可以 fulfill 或 archive */
    public static final String STATUS_PENDING = "pending";
    /** 已实现：已生成足迹，terminal */
    public static final String STATUS_FULFILLED = "fulfilled";
    /** 已归档：用户放弃或暂不打算去，terminal */
    public static final String STATUS_ARCHIVED = "archived";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    /** 心愿标题（也是生成足迹时的默认地点名） */
    @Column(nullable = false, length = 200)
    private String title;

    /** 目标目的地（也是生成足迹时的默认城市名） */
    @Column(length = 100)
    private String destination;

    @Column(length = 500)
    private String note;

    /** 目标年份，可空：只是愿望，不承诺具体日期 */
    @Column(name = "target_year")
    private Integer targetYear;

    @Column(length = 20, nullable = false)
    @Builder.Default
    private String status = STATUS_PENDING;

    /** 生成的手工足迹 id；删足迹时置空（心愿单保留） */
    @Column(name = "footprint_id")
    private Long footprintId;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @Column(name = "fulfilled_at")
    private LocalDateTime fulfilledAt;

    @PrePersist
    public void prePersist() {
        if (createdAt == null) {
            createdAt = LocalDateTime.now();
        }
        if (status == null) {
            status = STATUS_PENDING;
        }
    }
}