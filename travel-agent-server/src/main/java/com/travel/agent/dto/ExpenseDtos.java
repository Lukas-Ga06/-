package com.travel.agent.dto;

import com.travel.agent.entity.Expense;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

public class ExpenseDtos {

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ExpenseDTO {
        private Long id;
        private Long tripId;
        private String tripName;  // 仅总览接口填充
        private String category;
        private BigDecimal amount;
        private String note;
        private String paymentMethod;
        private String spentAt;   // yyyy-MM-dd
        private String createdAt; // yyyy-MM-dd HH:mm

        public static ExpenseDTO from(Expense e) {
            return ExpenseDTO.builder()
                    .id(e.getId())
                    .tripId(e.getTripId())
                    .category(e.getCategory())
                    .amount(e.getAmount())
                    .note(e.getNote())
                    .paymentMethod(e.getPaymentMethod())
                    .spentAt(e.getSpentAt() == null ? null : e.getSpentAt().toString())
                    .createdAt(e.getCreatedAt() == null ? null
                            : e.getCreatedAt().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")))
                    .build();
        }
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class AddExpenseRequest {
        @Size(max = 30, message = "长度不能超过 30 个字符")
        private String category;       // 餐饮/交通/住宿/门票/购物/其他
        @NotNull(message = "不能为空")
        @DecimalMin(value = "0.01", message = "必须大于 0")
        private BigDecimal amount;
        @Size(max = 500, message = "长度不能超过 500 个字符")
        private String note;
        @Pattern(regexp = "^\\d{4}-\\d{2}-\\d{2}$", message = "格式需为 yyyy-MM-dd")
        private String spentAt;        // yyyy-MM-dd，缺省今天
        @Size(max = 30, message = "长度不能超过 30 个字符")
        private String paymentMethod;  // 微信支付/支付宝/现金/银行卡，缺省现金
    }

    /**
     * 修改账单：只覆盖非 null 字段（金额传 0 会被服务层拒绝，不能当「未传」）。
     * 分类/支付方式非法值由服务层归一，与新增口径一致。
     */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class UpdateExpenseRequest {
        @Size(max = 30, message = "长度不能超过 30 个字符")
        private String category;
        @DecimalMin(value = "0.01", message = "必须大于 0")
        private BigDecimal amount;
        @Size(max = 500, message = "长度不能超过 500 个字符")
        private String note;
        @Pattern(regexp = "^\\d{4}-\\d{2}-\\d{2}$", message = "格式需为 yyyy-MM-dd")
        private String spentAt;
        @Size(max = 30, message = "长度不能超过 30 个字符")
        private String paymentMethod;
    }

    /** 跨行程记账总览（首页用） */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ExpenseOverview {
        private BigDecimal totalSpent;
        private BigDecimal monthSpent;
        private long count;
        private Map<String, BigDecimal> byPaymentMethod;
        private Map<String, BigDecimal> byCategory;
        private List<TripSpend> byTrip;
        private List<ExpenseDTO> recent;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TripSpend {
        private Long tripId;
        private String tripName;
        private BigDecimal total;
    }
}
