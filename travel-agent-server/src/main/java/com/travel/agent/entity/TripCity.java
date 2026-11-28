package com.travel.agent.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

/**
 * 行程城市：一次行程里按顺序经过的城市（V33）。
 *
 * <p>与 {@code trip.destination} 的关系：destination 是行程级的展示文本，城市表是可排序、
 * 可挂地点的一等数据；两者不做自动同步，避免「改一个猜另一个」。
 */
@Entity
@Table(name = "trip_city", indexes = {
        @Index(name = "uk_trip_city_name", columnList = "trip_id, city_name", unique = true),
        @Index(name = "idx_trip_city_order", columnList = "trip_id, sort_order")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TripCity {

    /** 用户手工维护（接口唯一写入值） */
    public static final String SOURCE_MANUAL = "manual";
    /** V33 回填的存量目的地：only 迁移写入，接口不接收 */
    public static final String SOURCE_MIGRATION = "migration";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "trip_id", nullable = false)
    private Long tripId;

    @Column(name = "city_name", length = 100, nullable = false)
    private String cityName;

    /** 城市编码（如高德 adcode），可选，不做校验 */
    @Column(name = "city_code", length = 50)
    private String cityCode;

    /** 行程内顺序，从 1 开始；排序接口会整体重写为 1..N */
    @Column(name = "sort_order", nullable = false)
    @Builder.Default
    private Integer sortOrder = 1;

    /** 停留起始天（行程第几天，1-based）；可空表示未指定 */
    @Column(name = "start_day")
    private Integer startDay;

    /** 停留结束天（行程第几天，1-based）；可空表示未指定 */
    @Column(name = "end_day")
    private Integer endDay;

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
        if (sortOrder == null) {
            sortOrder = 1;
        }
        if (source == null) {
            source = SOURCE_MANUAL;
        }
    }
}