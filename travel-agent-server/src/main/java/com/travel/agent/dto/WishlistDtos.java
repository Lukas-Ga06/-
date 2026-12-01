package com.travel.agent.dto;

import com.travel.agent.entity.Wishlist;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 心愿单（V40）请求与响应。
 *
 * <p>创建只收标题 / 目的地 / 备注 / 目标年份，状态恒为 {@code pending}；状态变化只经
 * {@code fulfill} 与 {@code archive} 两个动作，不接收客户端直接改状态。
 * 字段全部可空（标题必填由 Service 层 trim 后校验），PUT 语义与足迹一致：
 * null = 保持原值，空串 = 清空。
 */
public class WishlistDtos {

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class WishlistRequest {
        /** 心愿标题（创建时必填；生成足迹时作为默认地点名） */
        @Size(max = 200, message = "长度不能超过 200 个字符")
        private String title;
        /** 目标目的地（生成足迹时作为默认城市名） */
        @Size(max = 100, message = "长度不能超过 100 个字符")
        private String destination;
        @Size(max = 500, message = "长度不能超过 500 个字符")
        private String note;
        /** 目标年份，可空；只记录愿望，不承诺具体日期 */
        @Min(value = 1900, message = "不能早于 1900")
        @Max(value = 9999, message = "不能晚于 9999")
        private Integer targetYear;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class WishlistResponse {
        private Long id;
        private String title;
        private String destination;
        private String note;
        private Integer targetYear;
        /** pending / fulfilled / archived */
        private String status;
        /** 生成的手工足迹 id；未实现或已删除足迹时为 null */
        private Long footprintId;
        private String createdAt;
        private String fulfilledAt;

        public static WishlistResponse from(Wishlist wishlist) {
            return WishlistResponse.builder()
                    .id(wishlist.getId())
                    .title(wishlist.getTitle())
                    .destination(wishlist.getDestination())
                    .note(wishlist.getNote())
                    .targetYear(wishlist.getTargetYear())
                    .status(wishlist.getStatus())
                    .footprintId(wishlist.getFootprintId())
                    .createdAt(wishlist.getCreatedAt() == null ? null : wishlist.getCreatedAt().toString())
                    .fulfilledAt(wishlist.getFulfilledAt() == null ? null : wishlist.getFulfilledAt().toString())
                    .build();
        }
    }
}