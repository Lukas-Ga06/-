package com.travel.agent.dto;

import com.travel.agent.entity.Footprint;
import com.travel.agent.entity.FootprintPhoto;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 足迹（P1-1）请求与响应。
 *
 * <p>{@code source} 不接收客户端取值：接口创建的一律是 {@code manual}，{@code itinerary} 只由
 * 「完成行程项」自动同步产生（含 V35 回填）。{@code itineraryItemId} 同理只读。
 */
public class FootprintDtos {

    /** 新增 / 修改足迹；PUT 允许只带要改的字段（null = 保持原值） */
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

        public static FootprintResponse from(Footprint footprint, long photoCount) {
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
                    .build();
        }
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
}