package com.travel.agent.dto;

import com.travel.agent.entity.Footprint;
import com.travel.agent.entity.FootprintPhoto;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.List;

/**
 * 足迹（P1-1）请求与响应。
 *
 * <p>{@code source} 不接收客户端取值：接口创建的一律是 {@code manual}，{@code itinerary} 只由
 * 「完成行程项」自动同步产生（含 V35 回填）。{@code itineraryItemId} 同理只读。
 *
 * <p>V38 扩展字段（province / district / stayDays / companions / transportMode / perCapitaCost）
 * 全部可空：null = 没填（新增时就是未填，修改时保持原值），0 是合法值（例如独自出行的
 * {@code companions=0} 不能当未填）。省市取值集合的成员校验在 Service 层，DTO 只挡长度与数值下界。
 */
public class FootprintDtos {

    /** 新增 / 修改足迹；PUT 允许只带要改的字段（null = 保持原值，字符串传空串 = 清空） */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class FootprintRequest {
        /** 关联行程，可空；非空时必须属于当前用户 */
        private Long tripId;
        @Size(max = 100, message = "长度不能超过 100 个字符")
        private String cityName;
        @Size(max = 200, message = "长度不能超过 200 个字符")
        private String placeName;
        private Double latitude;
        private Double longitude;
        /** 到访时间：{@code yyyy-MM-ddTHH:mm:ss} 或 {@code yyyy-MM-dd}（后者按当天 00:00） */
        @Pattern(regexp = "^\\d{4}-\\d{2}-\\d{2}([T ]\\d{2}:\\d{2}(:\\d{2})?)?$",
                message = "格式需为 yyyy-MM-ddTHH:mm:ss 或 yyyy-MM-dd")
        private String visitedAt;
        @Size(max = 500, message = "长度不能超过 500 个字符")
        private String note;
        /** 省级行政区全称（34 选一，成员校验在 Service 层）；空白 = 未填 */
        @Size(max = 50, message = "长度不能超过 50 个字符")
        private String province;
        /** 区县（自由文本），可空 */
        @Size(max = 100, message = "长度不能超过 100 个字符")
        private String district;
        /** 停留天数（≥1），可空 */
        @Min(value = 1, message = "必须大于等于 1")
        private Integer stayDays;
        /** 同行人数（不含本人）：0 = 独自出行，可空 */
        @Min(value = 0, message = "不能为负数")
        private Integer companions;
        /** 交通方式（flight/train/drive/bus/ship/walk/other，成员校验在 Service 层） */
        @Size(max = 20, message = "长度不能超过 20 个字符")
        private String transportMode;
        /** 人均花费（≥0），可空；Jackson 输出为数字 */
        @DecimalMin(value = "0.00", message = "不能为负数")
        private BigDecimal perCapitaCost;
        /**
         * 标签名列表（V39）：null / 缺省 = 修改时不动现有标签；空数组 = 清空；
         * 名称由服务层 trim、忽略大小写去重并按用户词表复用，单条足迹最多 10 个。
         */
        @Size(max = 10, message = "每条足迹最多 10 个标签")
        private List<@Size(max = 20, message = "标签名不能超过 20 个字符") String> tags;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class FootprintResponse {
        private Long id;
        private Long tripId;
        private Long itineraryItemId;
        private String cityName;
        private String placeName;
        private Double latitude;
        private Double longitude;
        private String visitedAt;
        private String note;
        private String source;
        private String createdAt;
        /** 照片张数（列表页一次聚合，前端不必再逐个请求照片列表） */
        private long photoCount;
        private String province;
        private String district;
        private Integer stayDays;
        /** 同行人数（不含本人）：0 = 独自出行，null = 未填 */
        private Integer companions;
        private String transportMode;
        private BigDecimal perCapitaCost;
        /** 标签名（按名称升序，前端直接渲染成 Tag 列表） */
        private List<String> tags;
        /** 列表封面缩略图地址（第一张照片的 thumb）；没有照片时为 null */
        private String coverThumbUrl;

        public static FootprintResponse from(Footprint footprint, long photoCount, List<String> tags,
                                             String coverThumbUrl) {
            return FootprintResponse.builder()
                    .id(footprint.getId())
                    .tripId(footprint.getTripId())
                    .itineraryItemId(footprint.getItineraryItemId())
                    .cityName(footprint.getCityName())
                    .placeName(footprint.getPlaceName())
                    .latitude(footprint.getLatitude())
                    .longitude(footprint.getLongitude())
                    .visitedAt(footprint.getVisitedAt() == null ? null : footprint.getVisitedAt().toString())
                    .note(footprint.getNote())
                    .source(footprint.getSource())
                    .createdAt(footprint.getCreatedAt() == null ? null : footprint.getCreatedAt().toString())
                    .photoCount(photoCount)
                    .province(footprint.getProvince())
                    .district(footprint.getDistrict())
                    .stayDays(footprint.getStayDays())
                    .companions(footprint.getCompanions())
                    .transportMode(footprint.getTransportMode())
                    .perCapitaCost(footprint.getPerCapitaCost())
                    .tags(tags == null ? List.of() : List.copyOf(tags))
                    .coverThumbUrl(coverThumbUrl)
                    .build();
        }
    }

    /** 标签联想候选（GET /api/tags）：usageCount 用于按使用频次排序与展示 */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TagResponse {
        private Long id;
        private String name;
        private long usageCount;
    }

    /** 年度足迹计数（GET /api/footprints/years）：year = 到访年份，count = 当年足迹条数 */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class FootprintYearCount {
        private int year;
        private long count;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class FootprintPhotoResponse {
        private Long id;
        private Long footprintId;
        private String originalName;
        private String contentType;
        private Long sizeBytes;
        private Integer sortOrder;
        private String createdAt;
        /** 原图地址；<img> 不能自定义请求头，读取时需带 media-read 短期票据 */
        private String url;
        /** 缩略图地址（长边 480、JPEG）；图墙用它省流量，缺失时服务端懒生成 */
        private String thumbUrl;

        public static FootprintPhotoResponse from(FootprintPhoto photo) {
            return FootprintPhotoResponse.builder()
                    .id(photo.getId())
                    .footprintId(photo.getFootprintId())
                    .originalName(photo.getOriginalName())
                    .contentType(photo.getContentType())
                    .sizeBytes(photo.getSizeBytes())
                    .sortOrder(photo.getSortOrder())
                    .createdAt(photo.getCreatedAt() == null ? null : photo.getCreatedAt().toString())
                    .url("/api/footprint-photos/" + photo.getId() + "/raw")
                    .thumbUrl("/api/footprint-photos/" + photo.getId() + "/raw?variant=thumb")
                    .build();
        }
    }

    /**
     * 足迹统计（GET /api/footprints/stats）：一次聚合给全，地图与统计页共用省份维度。
     *
     * <p>口径：花费是按 `per_capita_cost × (companions + 1)` 的**估算**（companions 缺失按独自计），
     * 里程是按到访顺序的相邻城市坐标直线距离**估算**；无坐标足迹不计里程但计入总数，
     * 条数单独放在 {@code excludedCount}，不静默丢数据。
     */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class FootprintStatsResponse {
        private long footprintCount;
        /** 去重后的城市数（cityName 非空） */
        private long cityCount;
        /** 去重后的省份数（province 非空） */
        private long provinceCount;
        /** 无坐标、未计入里程的足迹条数 */
        private long excludedCount;
        /** 相邻有效坐标的球面直线距离合计（km，估算，保留 1 位小数） */
        private double totalMileageKm;
        /** 花费合计（估算） */
        private BigDecimal totalCost;
        /** 未填人均花费的条数 */
        private long missingCostCount;
        private List<ProvinceStat> byProvince;
        private List<YearStat> byYear;
        private List<TransportStat> byTransport;
    }

    /** 省份分布：footprintCount = 该省足迹数，cityCount = 该省去重城市数 */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ProvinceStat {
        private String province;
        private long footprintCount;
        private long cityCount;
    }

    /** 年度聚合：cost 为估算合计，missingCostCount 为未填人均花费的条数 */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class YearStat {
        private int year;
        private long footprintCount;
        private BigDecimal cost;
        private long missingCostCount;
    }

    /** 交通方式占比：transportMode 为 null 时归入 unset（不静默丢样本） */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TransportStat {
        private String transportMode;
        private long count;
    }
}