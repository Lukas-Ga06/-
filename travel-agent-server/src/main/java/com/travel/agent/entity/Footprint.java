package com.travel.agent.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

/**
 * 足迹：一次「真的到过」的地点记录（P1-1）。
 *
 * <p>与 {@code itinerary_item.visited_at} 的分工：那是行程项的打卡时间戳，随行程项生命周期存在；
 * 足迹是独立事实，删行程项、重置打卡或删整个行程都不会抹掉「去过」。因此
 * {@code tripId} / {@code itineraryItemId} 都是可空的逻辑外键。
 *
 * <p>{@code source} 区分来源：{@link #SOURCE_MANUAL} 用户手工记录，{@link #SOURCE_ITINERARY}
 * 由完成行程项自动同步（以及 V35 对存量 visited_at 的回填）。同一用户同一行程项至多一条
 * （唯一键 {@code uk_footprint_user_item}），所以「重置回未开始」只删自动足迹、不碰手工足迹。
 */
@Entity
@Table(name = "footprint", indexes = {
        @Index(name = "uk_footprint_user_item", columnList = "user_id, itinerary_item_id", unique = true),
        @Index(name = "idx_footprint_user_visited", columnList = "user_id, visited_at"),
        @Index(name = "idx_footprint_trip", columnList = "trip_id")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Footprint {

    /** 用户手工记录的足迹（接口唯一接收的取值） */
    public static final String SOURCE_MANUAL = "manual";
    /** 完成行程项自动同步 / V35 回填：重置为未开始时会被自动删除 */
    public static final String SOURCE_ITINERARY = "itinerary";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    /** 关联行程（可空）：删行程只把该列置空，足迹本身保留 */
    @Column(name = "trip_id")
    private Long tripId;

    /** 自动足迹的来源行程项（可空）：手工足迹为空；唯一键与 user_id 组合保证幂等 */
    @Column(name = "itinerary_item_id")
    private Long itineraryItemId;

    @Column(name = "city_name", length = 100)
    private String cityName;

    @Column(name = "place_name", length = 200, nullable = false)
    private String placeName;

    @Column(name = "latitude")
    private Double latitude;

    @Column(name = "longitude")
    private Double longitude;

    /** 实际到访时间（只有真的去过才写，计划时间不算） */
    @Column(name = "visited_at", nullable = false)
    private LocalDateTime visitedAt;

    @Column(length = 500)
    private String note;

    @Column(length = 20, nullable = false)
    @Builder.Default
    private String source = SOURCE_MANUAL;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @PrePersist
    public void prePersist() {
        if (createdAt == null) {
            createdAt = LocalDateTime.now();
        }
        if (source == null) {
            source = SOURCE_MANUAL;
        }
        if (visitedAt == null) {
            visitedAt = LocalDateTime.now();
        }
    }
}