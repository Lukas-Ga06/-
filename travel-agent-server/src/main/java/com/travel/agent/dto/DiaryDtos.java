package com.travel.agent.dto;

import com.travel.agent.entity.TravelDiary;
import com.travel.agent.entity.TravelDiaryPhoto;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 旅行日记（P1-1）请求与响应。
 *
 * <p>归属三件套都可空且互相独立：只按日期写的日常回顾不挂行程，挂到足迹上的日记也不必
 * 同时挂行程。服务端只校验「给出来的归属确实属于当前用户」，不替用户推断关联关系。
 */
public class DiaryDtos {

    /** 新增 / 修改日记；PUT 允许只带要改的字段（null = 保持原值） */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TravelDiaryRequest {
        /** 关联行程，可空；非空时必须属于当前用户 */
        private Long tripId;
        /** 关联足迹，可空；非空时必须属于当前用户 */
        private Long footprintId;
        /** 内容日期 yyyy-MM-dd（新增必填） */
        @Pattern(regexp = "^\\d{4}-\\d{2}-\\d{2}$", message = "格式需为 yyyy-MM-dd")
        private String diaryDate;
        /** 正文（新增必填，去空白后不能为空） */
        @Size(max = 20000, message = "长度不能超过 20000 个字符")
        private String content;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TravelDiaryResponse {
        private Long id;
        private Long tripId;
        private Long footprintId;
        /** yyyy-MM-dd */
        private String diaryDate;
        private String content;
        private String createdAt;
        /** 照片张数（列表页一次聚合） */
        private long photoCount;

        public static TravelDiaryResponse from(TravelDiary diary, long photoCount) {
            return TravelDiaryResponse.builder()
                    .id(diary.getId())
                    .tripId(diary.getTripId())
                    .footprintId(diary.getFootprintId())
                    .diaryDate(diary.getDiaryDate() == null ? null : diary.getDiaryDate().toString())
                    .content(diary.getContent())
                    .createdAt(diary.getCreatedAt() == null ? null : diary.getCreatedAt().toString())
                    .photoCount(photoCount)
                    .build();
        }
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DiaryPhotoResponse {
        private Long id;
        private Long diaryId;
        private String originalName;
        private String contentType;
        private Long sizeBytes;
        private Integer sortOrder;
        private String createdAt;
        /** 原图地址；<img> 不能自定义请求头，读取时需带 media-read 短期票据 */
        private String url;

        public static DiaryPhotoResponse from(TravelDiaryPhoto photo) {
            return DiaryPhotoResponse.builder()
                    .id(photo.getId())
                    .diaryId(photo.getDiaryId())
                    .originalName(photo.getOriginalName())
                    .contentType(photo.getContentType())
                    .sizeBytes(photo.getSizeBytes())
                    .sortOrder(photo.getSortOrder())
                    .createdAt(photo.getCreatedAt() == null ? null : photo.getCreatedAt().toString())
                    .url("/api/diary-photos/" + photo.getId() + "/raw")
                    .build();
        }
    }
}