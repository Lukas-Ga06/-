package com.travel.agent.dto;

import com.travel.agent.entity.TripCity;
import com.travel.agent.entity.TripPlace;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/** 行程城市与地点（P0-2）：城市列表/排序、地点列表/增删改。 */
public class CityPlaceDtos {

    /** 创建城市（source 不对外暴露，服务端写 manual） */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TripCityRequest {
        @NotBlank(message = "不能为空")
        @Size(max = 100, message = "长度不能超过 100 个字符")
        private String cityName;
        @Size(max = 50, message = "长度不能超过 50 个字符")
        private String cityCode;
        private Integer sortOrder;
        private Integer startDay;
        private Integer endDay;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TripCityResponse {
        private Long id;
        private Long tripId;
        private String cityName;
        private String cityCode;
        private Integer sortOrder;
        private Integer startDay;
        private Integer endDay;
        private String source;
        /** ISO-8601（yyyy-MM-ddTHH:mm:ss）；存量迁移行为回填时间 */
        private String createdAt;

        public static TripCityResponse from(TripCity city) {
            return TripCityResponse.builder()
                    .id(city.getId())
                    .tripId(city.getTripId())
                    .cityName(city.getCityName())
                    .cityCode(city.getCityCode())
                    .sortOrder(city.getSortOrder())
                    .startDay(city.getStartDay())
                    .endDay(city.getEndDay())
                    .source(city.getSource())
                    .createdAt(city.getCreatedAt() == null ? null : city.getCreatedAt().toString())
                    .build();
        }
    }

    /** 城市排序：必须恰好覆盖该行程全部城市，数组顺序即新的 1..N 顺序 */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class CityOrderRequest {
        @NotNull(message = "不能为空")
        private List<Long> cityIds;
    }

    /** 创建地点 */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TripPlaceRequest {
        private Long tripCityId;
        @Size(max = 100, message = "长度不能超过 100 个字符")
        private String poiId;
        @NotBlank(message = "不能为空")
        @Size(max = 200, message = "长度不能超过 200 个字符")
        private String name;
        @Size(max = 300, message = "长度不能超过 300 个字符")
        private String address;
        private Double latitude;
        private Double longitude;
        @Size(max = 300, message = "长度不能超过 300 个字符")
        private String note;
        @Size(max = 20, message = "长度不能超过 20 个字符")
        private String source;
    }

    /**
     * 更新地点：只覆盖非 null 字段（latitude/longitude 传 0 是合法值，不能用 0 当「未传」）。
     * name 若传必须非空白，由服务层校验；不在 DTO 上加 @NotBlank，否则「只改备注」会被 400 挡掉。
     */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TripPlaceUpdateRequest {
        private Long tripCityId;
        @Size(max = 100, message = "长度不能超过 100 个字符")
        private String poiId;
        @Size(max = 200, message = "长度不能超过 200 个字符")
        private String name;
        @Size(max = 300, message = "长度不能超过 300 个字符")
        private String address;
        private Double latitude;
        private Double longitude;
        @Size(max = 300, message = "长度不能超过 300 个字符")
        private String note;
        @Size(max = 20, message = "长度不能超过 20 个字符")
        private String source;
    }

    /** 地点搜索候选（高德 POI；未配置高德时返回空数组，由前端退回手工录入） */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PlaceSuggestion {
        private String poiId;
        private String name;
        private String address;
        private Double latitude;
        private Double longitude;
        private String source;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TripPlaceResponse {
        private Long id;
        private Long tripId;
        private Long tripCityId;
        private String poiId;
        private String name;
        private String address;
        private Double latitude;
        private Double longitude;
        private String source;
        private String sourceFetchedAt;
        private String note;
        private String createdAt;

        public static TripPlaceResponse from(TripPlace place) {
            return TripPlaceResponse.builder()
                    .id(place.getId())
                    .tripId(place.getTripId())
                    .tripCityId(place.getTripCityId())
                    .poiId(place.getPoiId())
                    .name(place.getName())
                    .address(place.getAddress())
                    .latitude(place.getLatitude())
                    .longitude(place.getLongitude())
                    .source(place.getSource())
                    .sourceFetchedAt(place.getSourceFetchedAt() == null ? null : place.getSourceFetchedAt().toString())
                    .note(place.getNote())
                    .createdAt(place.getCreatedAt() == null ? null : place.getCreatedAt().toString())
                    .build();
        }
    }
}