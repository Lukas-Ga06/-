package com.travel.agent.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

/**
 * 行程地点（V33）：挂在一趟行程（可选挂在某个行程城市）下的 POI。
 *
 * <p>行程项与照片通过可空的 {@code trip_place_id} 关联到这里；地点被删除时由
 * {@code TripPlaceService} 把引用置空，不删除行程项/照片本身。
 */
@Entity
@Table(name = "trip_place", indexes = {
        @Index(name = "idx_trip_place_trip", columnList = "trip_id"),
        @Index(name = "idx_trip_place_city", columnList = "trip_city_id")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TripPlace {

    public static final String SOURCE_MANUAL = "manual";
    public static final String SOURCE_AMAP = "amap";
    public static final String SOURCE_AI = "ai";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "trip_id", nullable = false)
    private Long tripId;

    /** 所属行程城市；可空（地点可以只挂行程不挂城市） */
    @Column(name = "trip_city_id")
    private Long tripCityId;

    /** 外部 POI 标识（如高德 POI id），可选 */
    @Column(name = "poi_id", length = 100)
    private String poiId;

    @Column(length = 200, nullable = false)
    private String name;

    @Column(length = 300)
    private String address;

    /** WGS-84 纬度（与全仓坐标契约一致） */
    @Column
    private Double latitude;

    /** WGS-84 经度 */
    @Column
    private Double longitude;

    /** manual / amap / ai；非法值由服务端归一成 manual */
    @Column(length = 20, nullable = false)
    @Builder.Default
    private String source = SOURCE_MANUAL;

    /** 来源数据的抓取时间；手工地点为空 */
    @Column(name = "source_fetched_at")
    private LocalDateTime sourceFetchedAt;

    @Column(length = 300)
    private String note;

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
    }
}