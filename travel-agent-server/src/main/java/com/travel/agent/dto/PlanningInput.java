package com.travel.agent.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.travel.agent.exception.BusinessException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;

/** 仅用于规划页新建行程。攻略正文不属于此契约。 */
public record PlanningInput(
        @NotBlank @Size(max = 60) String destination,
        @Size(max = 60) String origin,
        @Min(1) @Max(30) @JsonDeserialize(using = WholeNumber.class) Integer days,
        LocalDate startDate, LocalDate endDate,
        @NotNull @Min(1) @Max(20) @JsonDeserialize(using = WholeNumber.class) Integer adults,
        @NotNull @Min(0) @Max(19) @JsonDeserialize(using = WholeNumber.class) Integer kids,
        @DecimalMin("0.01") @DecimalMax("1000000") @Digits(integer = 7, fraction = 2) BigDecimal budgetCny,
        @Pattern(regexp = "alone|partner|friends|parents|kids|other") String companion,
        @Pattern(regexp = "relaxed|balanced|packed") String pace,
        @Size(max = 8) List<@NotBlank @Size(max = 30) String> interests,
        @Size(max = 8) List<@NotBlank @Size(max = 30) String> focus,
        @Size(max = 500) String notes, @Size(max = 300) String locked,
        @Size(max = 3) @JsonDeserialize(contentUsing = WholeNumber.class) List<@NotNull @Min(1) @Max(6000) Integer> guideLengths,
        @Min(1) @Max(20) @JsonDeserialize(using = WholeNumber.class) Integer rooms,
        @Valid Meals meals, Boolean includeIntercity,
        @Size(max = 30) List<@NotNull @Valid Appointment> appointments,
        @Valid GuideDtos.Selection guideSelection) {

    private static final java.util.regex.Pattern LINK =
            java.util.regex.Pattern.compile("(?i)(?:https?://|www\\.)\\S*+");

    public record Meals(@Min(0) @JsonDeserialize(using = WholeNumber.class) Integer breakfast,
                        @Min(0) @JsonDeserialize(using = WholeNumber.class) Integer lunch,
                        @Min(0) @JsonDeserialize(using = WholeNumber.class) Integer dinner) {
    }

    public record Appointment(@NotBlank @Size(max = 100) String title,
                              @NotNull @Min(1) @JsonDeserialize(using = WholeNumber.class) Integer day,
                              @NotNull @Pattern(regexp = "(?:[01]\\d|2[0-3]):[0-5]\\d") String start,
                              @NotNull @Pattern(regexp = "(?:[01]\\d|2[0-3]):[0-5]\\d") String end) {
    }

    // Jackson 默认会将 2.5 人静默截成 2 人，只收紧表单字段。
    public static final class WholeNumber extends JsonDeserializer<Integer> {
        @Override
        public Integer deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (!parser.hasToken(JsonToken.VALUE_NUMBER_INT)) {
                return context.reportInputMismatch(Integer.class, "请填写整数");
            }
            return parser.getIntValue();
        }
    }

    @JsonAnySetter
    public void rejectUnknown(String key, Object value) {
        throw new IllegalArgumentException("规划表单包含未支持的字段");
    }

    public int duration() {
        return startDate == null ? days : Math.toIntExact(ChronoUnit.DAYS.between(startDate, endDate) + 1);
    }

    public int partySize() {
        return Math.addExact(adults, kids);
    }

    private void validateDates() {
        if (startDate == null && endDate == null && days != null) return;
        if (startDate == null || endDate == null) {
            throw new BusinessException(400, "请填写天数或完整起止日期");
        }
        if (startDate.getYear() < 1 || endDate.getYear() > 9999 || endDate.isBefore(startDate)
                || ChronoUnit.DAYS.between(startDate, endDate) >= 30
                || days != null && days != duration()) {
            throw new BusinessException(400, "请核对起止日期和天数，行程应为 1 至 30 天");
        }
    }

    public void validateRequirements() {
        validateDates();
        if (partySize() > 20) {
            throw new BusinessException(400, "同行人数合计不能超过 20 人");
        }
        if (guideLengths != null && guideLengths.stream().mapToInt(Integer::intValue).sum() > 15000) {
            throw new BusinessException(400, "攻略合计不能超过 15000 字");
        }
        if (meals != null && (tooMany(meals.breakfast()) || tooMany(meals.lunch()) || tooMany(meals.dinner()))) {
            throw new BusinessException(400, "每种餐次不能超过行程天数");
        }
        if (appointments != null) {
            for (int i = 0; i < appointments.size(); i++) {
                Appointment item = appointments.get(i);
                rejectQueryLink(item.title());
                if (item.day() > duration() || item.start().compareTo(item.end()) >= 0) {
                    throw new BusinessException(400, "请核对预约日期和时段");
                }
                for (int j = 0; j < i; j++) {
                    Appointment previous = appointments.get(j);
                    if (item.day().equals(previous.day()) && item.start().compareTo(previous.end()) < 0
                            && item.end().compareTo(previous.start()) > 0) {
                        throw new BusinessException(400, "同一天的预约时间不能重叠");
                    }
                }
            }
        }
    }

    private static void rejectQueryLink(CharSequence value) {
        var links = LINK.matcher(value);
        while (links.find()) {
            if (links.group().contains("?")) {
                throw new BusinessException(400, "请移除需求中含查询参数的链接");
            }
        }
    }

    private boolean tooMany(Integer count) {
        return count != null && count > duration();
    }

    /** 会话与规划器只使用同一份已核对需求，忽略客户端的自由文本 message。 */
    public String summary() {
        StringBuilder text = new StringBuilder("规划行程，目的地：").append(destination.trim())
                .append("，共 ").append(duration()).append(" 天，成人 ").append(adults).append(" 人");
        if (kids > 0) text.append("，儿童 ").append(kids).append(" 人");
        if (origin != null && !origin.isBlank()) text.append("，出发地：").append(origin.trim());
        if (startDate != null) text.append("，").append(startDate).append(" 至 ").append(endDate);
        if (budgetCny != null) text.append("，总预算 ").append(budgetCny.toPlainString()).append(" 元");
        if (companion != null) text.append("，同行类型：").append(switch (companion) {
            case "alone" -> partySize() == 1 ? "独自出行" : "多人";
            case "partner" -> "伴侣";
            case "friends" -> "朋友";
            case "parents" -> "带父母";
            case "kids" -> "带儿童";
            default -> "其他";
        });
        if (pace != null) text.append("，节奏：").append(switch (pace) {
            case "relaxed" -> "轻松悠闲";
            case "packed" -> "尽量多玩";
            default -> "张弛有度";
        });
        if (interests != null && !interests.isEmpty()) text.append("，偏好：").append(String.join("、", interests));
        if (focus != null && !focus.isEmpty()) text.append("，重点：").append(String.join("、", focus));
        if (locked != null && !locked.isBlank()) text.append("，不可修改：").append(locked.trim());
        if (notes != null && !notes.isBlank()) text.append("，特别要求：").append(notes.trim());
        rejectQueryLink(text);
        if (text.length() > com.travel.agent.entity.ConversationMessage.MAX_CONTENT_LENGTH) {
            throw new BusinessException(400, "需求过长，请缩短特别要求或不可修改项");
        }
        return text.toString();
    }
}
