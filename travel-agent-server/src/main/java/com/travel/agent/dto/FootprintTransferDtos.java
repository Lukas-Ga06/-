package com.travel.agent.dto;

import com.alibaba.excel.annotation.ExcelProperty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.List;

/**
 * 足迹导入导出（M5）。
 *
 * <p>JSON 是完整快照：V38 全字段 + 标签 + 照片元数据（存储 key，不含二进制——照片文件
 * 不随导出迁移，导入时也不还原）。xlsx 是面向人的表格：同样覆盖 V38 全字段，标签用
 * 逗号分隔；照片列没有，导入时忽略照片。
 *
 * <p>导入只认**当前账号**：JSON 的 {@code username} 与登录用户不一致直接 403（防止把别人的
 * 导出导进自己账号，或把自己的导出导进别人账号）；xlsx 没有来源身份，但所有 tripId 都要
 * 经过归属校验，跨用户行程引用会被逐行拒绝。
 */
public class FootprintTransferDtos {

    public static final int FORMAT_VERSION = 1;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ExportBundle {
        private int formatVersion;
        private String exportedAt;
        private String username;
        private int count;
        private List<ExportRow> footprints;
    }

    /** JSON 导出的单条足迹；字段与 FootprintRequest 对齐，另带 source / 标签 / 照片元数据 */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ExportRow {
        private Long tripId;
        private String cityName;
        private String placeName;
        private Double latitude;
        private Double longitude;
        private String visitedAt;
        private String note;
        private String province;
        private String district;
        private Integer stayDays;
        private Integer companions;
        private String transportMode;
        private BigDecimal perCapitaCost;
        private String source;
        private List<String> tags;
        private List<PhotoMeta> photos;
    }

    /** 照片只导出元数据；storageKey 仅作清单与运维对账，导入不还原文件 */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PhotoMeta {
        private String originalName;
        private String contentType;
        private Long sizeBytes;
        private Integer sortOrder;
        private String storageKey;
    }

    /** xlsx 行：中文表头，导出即模板；标签用逗号分隔 */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ExcelRow {
        @ExcelProperty("到访时间")
        private String visitedAt;
        @ExcelProperty("地点")
        private String placeName;
        @ExcelProperty("城市")
        private String cityName;
        @ExcelProperty("省份")
        private String province;
        @ExcelProperty("区县")
        private String district;
        @ExcelProperty("纬度")
        private Double latitude;
        @ExcelProperty("经度")
        private Double longitude;
        @ExcelProperty("交通方式")
        private String transportMode;
        @ExcelProperty("同行人数")
        private Integer companions;
        @ExcelProperty("停留天数")
        private Integer stayDays;
        @ExcelProperty("人均花费")
        private BigDecimal perCapitaCost;
        @ExcelProperty("备注")
        private String note;
        @ExcelProperty("标签")
        private String tags;
        @ExcelProperty("行程ID")
        private Long tripId;
        @ExcelProperty("来源")
        private String source;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ImportReport {
        private String mode;
        private boolean dryRun;
        private int total;
        private int created;
        private int updated;
        private int skipped;
        private List<ImportError> errors;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ImportError {
        /** xlsx 行号（表头算第 1 行）或 JSON 数组下标 + 1 */
        private int row;
        private String message;
    }
}