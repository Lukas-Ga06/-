package com.travel.agent.dto;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public final class GuideDtos {
    private GuideDtos() {}

    public enum Kind { TEXT, PLACE, QUOTE, LINK }
    public enum Unit { PERSON, ROOM_NIGHT, TOTAL }
    public enum Platform { BLOG, MERCHANT, PERSONAL, OTHER }
    public enum SourceStatus { PARSED, LINK_ONLY, NEEDS_INPUT }

    public record PreviewRequest(
            @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{1,64}") String previewRequestId,
            @NotBlank @Size(max = 60) String destination,
            @NotEmpty @Size(max = 3) List<@NotNull @Valid Source> sources) {}

    public static final class Consent extends JsonDeserializer<Boolean> {
        @Override
        public Boolean deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (!parser.hasToken(JsonToken.VALUE_TRUE) && !parser.hasToken(JsonToken.VALUE_FALSE)) {
                return context.reportInputMismatch(Boolean.class, "请明确选择是否授权");
            }
            return parser.getBooleanValue();
        }
    }

    public enum Nature { EXPERIENCE, PROMOTION, PREFERENCE, SEARCH, OFFICIAL, OFFER }
    public enum Category { ATTRACTION, RESTAURANT, HOTEL }
    public enum CoordinateSystem { GCJ02, WGS84, BD09, UNKNOWN }

    public record GuidePlace(@Size(max = 40) String city, @Size(max = 40) String branch,
                             @Size(max = 80) String address,
                             @Pattern(regexp = "[A-Za-z0-9_-]{1,20}") String provider,
                             @Pattern(regexp = "[A-Za-z0-9_-]{1,48}") String poiId,
                             @DecimalMin("-90") @DecimalMax("90") @Digits(integer = 2, fraction = 7) BigDecimal lat,
                             @DecimalMin("-180") @DecimalMax("180") @Digits(integer = 3, fraction = 7) BigDecimal lng,
                             CoordinateSystem system) {}

    public record QuoteTerms(LocalDate date, LocalDate validUntil, @Size(max = 24) String audience,
                             @Min(1) @Max(9999) @JsonDeserialize(using = PlanningInput.WholeNumber.class) Integer quantity,
                             @Pattern(regexp = "[A-Z]{3}") String currency, Boolean taxIncluded,
                             @Size(max = 32) String roomType, @Size(max = 40) String scope) {}

    public record GuideEvidence(@NotNull String id, @NotNull String sourceId, Integer line, Integer segment,
                                @NotNull String name, @NotNull GuidePlace place, BigDecimal amount, Unit unit,
                                QuoteTerms terms, Slot slot, boolean searchHint, Category category) {}

    public record Source(
            @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{1,32}") String sourceId,
            @NotNull Kind kind, @NotNull @JsonDeserialize(using = Consent.class) Boolean authorized, Platform platform,
            @Size(max = 120) String title, @Size(max = 2048) String url,
            @Size(max = 6000) String content, @Size(max = 60) String name,
            @DecimalMin("0") @DecimalMax("1000000") @Digits(integer = 7, fraction = 2) BigDecimal amount,
            Unit unit, @Valid GuidePlace place, @Valid QuoteTerms terms,
            @Pattern(regexp = "[A-Za-z0-9_-]{1,64}") String postId, LocalDate publishedOn, Nature nature) {}

    public record SourceView(@NotNull String sourceId, @NotNull Kind kind, @NotNull Platform platform,
                             String origin, @NotNull SourceStatus status, String groupId, String similarTo,
                             LocalDate publishedOn, Instant capturedAt, Nature nature) {}

    /** line 从 1 开始，手填项不引用正文；原始值只来自首次提取。 */
    @lombok.Builder(toBuilder = true)
    public record Candidate(@NotNull String candidateId, @NotNull String sourceId, Integer line,
                            @NotNull String name, BigDecimal amount, Unit unit,
                            @NotNull String originalName, BigDecimal originalAmount, Unit originalUnit,
                            boolean edited, boolean included, boolean required, Slot slot,
                            @NotNull List<String> missing, List<GuideEvidence> evidence, int independentSources,
                            boolean placeConfirmed, String quoteId, boolean pricePending, boolean manualPrice,
                            Instant reviewedAt, List<String> conflicts, List<String> notices,
                            Category category, Integer durationMinutes) {}

    public record Slot(@NotNull @Min(1) @jakarta.validation.constraints.Max(30)
                       @JsonDeserialize(using = PlanningInput.WholeNumber.class) Integer day,
                       @NotNull @Pattern(regexp = "(?:[01]\\d|2[0-3]):[0-5]\\d") String start,
                       @NotNull @Pattern(regexp = "(?:[01]\\d|2[0-3]):[0-5]\\d") String end) {}

    public record Preview(@NotNull String previewId, int revision, @NotNull Instant expiresAt,
                          @NotNull String destination, @NotNull List<SourceView> sources,
                          @NotNull List<Candidate> candidates, @NotNull List<String> conflicts) {}

    public record Edit(@NotBlank @Size(max = 12) String candidateId, @Size(max = 60) String name,
                       @DecimalMin("0") @DecimalMax("1000000") @Digits(integer = 7, fraction = 2) BigDecimal amount,
                       Unit unit, Boolean included, Boolean required, @Valid Slot slot, Boolean clearSlot,
                       @Size(max = 12) String mergeWith, Boolean split, Boolean confirmPlace,
                       @Size(max = 12) String quoteId, Boolean pricePending, Category category,
                       @Min(5) @jakarta.validation.constraints.Max(720)
                       @JsonDeserialize(using = PlanningInput.WholeNumber.class) Integer durationMinutes) {}

    public record Resolution(@NotNull @Min(1) @JsonDeserialize(using = PlanningInput.WholeNumber.class) Integer expectedRevision,
                             @NotEmpty @Size(max = 30) List<@NotNull @Valid Edit> edits) {}

    public record Selection(@NotBlank @Size(max = 36) String previewId,
                            @NotNull @Min(1) @JsonDeserialize(using = PlanningInput.WholeNumber.class) Integer revision,
                            @NotEmpty @Size(max = 30) List<@NotBlank @Size(max = 12) String> candidateIds) {}
}
