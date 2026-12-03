package com.travel.agent.entity;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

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
 *
 * <p>扩展字段（V38）的取值来源：{@code province} 按城市白名单（{@code data/city-provinces.json}）
 * 补空值，用户填过的永远优先，不从区县/景点名推断；{@code companions} 由行程同步按
 * {@code trip.party_size - 1} 写入（用户的声明值）；{@code district} / {@code stayDays} /
 * {@code transportMode} / {@code perCapitaCost} 一律留 NULL 等用户手工补记。
 * 全部可空，NULL 表示「没填」，与 0（例如独自出行）区分。
 */
@Entity
@Table(name = "footprint", indexes = {
        @Index(name = "uk_footprint_user_item", columnList = "user_id, itinerary_item_id", unique = true),
        @Index(name = "idx_footprint_user_visited", columnList = "user_id, visited_at"),
        @Index(name = "idx_footprint_trip", columnList = "trip_id"),
        // V38：服务「按省筛选列表」与「按省聚合」两类查询
        @Index(name = "idx_footprint_user_province", columnList = "user_id, province")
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

    /**
     * 省级行政区全称（省 / 自治区 / 直辖市 / 特别行政区，34 个）：{@code province} 只收这里的取值。
     * 保序（行政区划标准顺序）用于前端下拉与地图着色，成员校验在 Service 层。
     */
    public static final Set<String> PROVINCES = Collections.unmodifiableSet(new LinkedHashSet<>(List.of(
            "北京市", "天津市", "河北省", "山西省", "内蒙古自治区",
            "辽宁省", "吉林省", "黑龙江省",
            "上海市", "江苏省", "浙江省", "安徽省", "福建省", "江西省", "山东省",
            "河南省", "湖北省", "湖南省", "广东省", "广西壮族自治区", "海南省",
            "重庆市", "四川省", "贵州省", "云南省", "西藏自治区",
            "陕西省", "甘肃省", "青海省", "宁夏回族自治区", "新疆维吾尔自治区",
            "台湾省", "香港特别行政区", "澳门特别行政区")));

    /** 交通方式取值（落库与接口都用这组英文 key）：成员校验在 Service 层 */
    public static final Set<String> TRANSPORT_MODES = Set.of(
            "flight", "train", "drive", "bus", "ship", "walk", "other");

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

    /** 省级行政区全称（{@link #PROVINCES}），可空：未填就是不知道，不猜 */
    @Column(length = 50)
    private String province;

    /** 区县（自由文本，可空）：比省更细的定位，不参与聚合 */
    @Column(length = 100)
    private String district;

    /** 停留天数（≥1），可空：只有用户真的填了才有值 */
    @Column(name = "stay_days")
    private Integer stayDays;

    /** 同行人数（不含本人）：0 = 独自出行；行程同步按 {@code party_size - 1} 写入 */
    @Column
    private Integer companions;

    /** 交通方式（{@link #TRANSPORT_MODES}），可空 */
    @Column(name = "transport_mode", length = 20)
    private String transportMode;

    /** 人均花费，可空：累计值意义不明确（一次到访可能在多个城市产生花费），只记用户填的 */
    @Column(name = "per_capita_cost", precision = 12, scale = 2)
    private BigDecimal perCapitaCost;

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