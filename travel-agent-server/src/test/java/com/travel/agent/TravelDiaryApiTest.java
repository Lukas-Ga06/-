package com.travel.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.travel.agent.support.IntegrationTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 旅行日记 API（P1-1）：CRUD、按行程/足迹过滤、归属隔离、字段校验与照片通道。
 *
 * <p>产品口径：日记是用户写下的正文，删行程/删足迹只会解绑关联（{@code tripId}/
 * {@code footprintId} 置空），正文与照片永远保留。
 */
class TravelDiaryApiTest extends IntegrationTestSupport {

    private static byte[] pngBytes() {
        return new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13};
    }

    private static MockMultipartFile pngFile() {
        return new MockMultipartFile("file", "西湖.png", "image/png", pngBytes());
    }

    private long createTrip(Account account, String destination, LocalDate start, int days) throws Exception {
        String body = """
                {"name":"日记测试行程","destination":"%s","startDate":"%s","endDate":"%s","budget":3000,"partySize":1}
                """.formatted(destination, start, start.plusDays(days - 1L));
        return body(mockMvc.perform(post("/api/trips")
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andReturn()).path("data").path("id").asLong();
    }

    private long createFootprint(Account account, Long tripId, String placeName) throws Exception {
        String tripField = tripId == null ? "null" : String.valueOf(tripId);
        String body = """
                {"tripId":%s,"placeName":"%s","cityName":"杭州","visitedAt":"2026-05-02"}
                """.formatted(tripField, placeName);
        return body(mockMvc.perform(post("/api/footprints")
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andReturn()).path("data").path("id").asLong();
    }

    private JsonNode createDiary(Account account, Long tripId, Long footprintId, String date, String content)
            throws Exception {
        String tripField = tripId == null ? "null" : String.valueOf(tripId);
        String footprintField = footprintId == null ? "null" : String.valueOf(footprintId);
        String body = """
                {"tripId":%s,"footprintId":%s,"diaryDate":"%s","content":"%s"}
                """.formatted(tripField, footprintField, date, content);
        return body(mockMvc.perform(post("/api/diaries")
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andReturn()).path("data");
    }

    @Test
    @DisplayName("日记 CRUD：新增 → 列表（日期倒序）→ 按行程/足迹过滤 → 修改 → 删除")
    void diaryCrudAndFilters() throws Exception {
        Account account = registerNew();
        long tripId = createTrip(account, "杭州", LocalDate.now().minusDays(3), 3);
        long footprintId = createFootprint(account, tripId, "西湖");

        JsonNode tripDiary = createDiary(account, tripId, footprintId, "2026-05-02", "今天去了西湖");
        long diaryId = tripDiary.path("id").asLong();
        assertThat(tripDiary.path("diaryDate").asText()).isEqualTo("2026-05-02");
        assertThat(tripDiary.path("content").asText()).isEqualTo("今天去了西湖");
        assertThat(tripDiary.path("tripId").asLong()).isEqualTo(tripId);
        assertThat(tripDiary.path("footprintId").asLong()).isEqualTo(footprintId);
        assertThat(tripDiary.path("photoCount").asLong()).isZero();

        // 只按日期的日常回顾：tripId / footprintId 都为空
        JsonNode looseDiary = createDiary(account, null, null, "2026-05-03", "在家的普通一天");
        assertThat(looseDiary.path("tripId").isNull()).isTrue();
        assertThat(looseDiary.path("footprintId").isNull()).isTrue();

        // 默认列表：内容日期倒序（05-03 在前）
        mockMvc.perform(get("/api/diaries").header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].diaryDate").value("2026-05-03"))
                .andExpect(jsonPath("$.pagination.total").value(2));
        mockMvc.perform(get("/api/diaries").param("tripId", String.valueOf(tripId))
                        .header("Authorization", account.bearer()))
                .andExpect(jsonPath("$.pagination.total").value(1))
                .andExpect(jsonPath("$.data[0].id").value(diaryId));
        mockMvc.perform(get("/api/diaries").param("footprintId", String.valueOf(footprintId))
                        .header("Authorization", account.bearer()))
                .andExpect(jsonPath("$.pagination.total").value(1));
        mockMvc.perform(get("/api/diaries")
                        .param("tripId", String.valueOf(tripId))
                        .param("footprintId", String.valueOf(footprintId))
                        .header("Authorization", account.bearer()))
                .andExpect(jsonPath("$.pagination.total").value(1));

        // PUT 只覆盖传入字段：不带 tripId 时关联保持不变
        mockMvc.perform(put("/api/diaries/" + diaryId)
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"改过的正文\",\"diaryDate\":\"2026-05-04\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content").value("改过的正文"))
                .andExpect(jsonPath("$.data.diaryDate").value("2026-05-04"))
                .andExpect(jsonPath("$.data.tripId").value(tripId))
                .andExpect(jsonPath("$.data.footprintId").value(footprintId));

        mockMvc.perform(delete("/api/diaries/" + diaryId).header("Authorization", account.bearer()))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/diaries").header("Authorization", account.bearer()))
                .andExpect(jsonPath("$.pagination.total").value(1));
        mockMvc.perform(put("/api/diaries/" + diaryId)
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"已删除\"}"))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("字段校验：日记日期必填且格式合法、正文去空白后不能为空")
    void diaryValidation() throws Exception {
        Account account = registerNew();
        mockMvc.perform(post("/api/diaries")
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"没有日期\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("日期")));
        mockMvc.perform(post("/api/diaries")
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"diaryDate\":\"2026-13-01\",\"content\":\"日期不存在\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/diaries")
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"diaryDate\":\"2026-05-02\",\"content\":\"   \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("内容")));
        mockMvc.perform(post("/api/diaries")
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"diaryDate\":\"2026-02-30\",\"content\":\"不存在的日期\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("归属隔离：别人的日记读写 404、别人的行程/足迹不能挂、列表按 user_id 隔离")
    void diaryOwnershipIsolated() throws Exception {
        Account owner = registerNew();
        Account intruder = registerNew();
        long tripId = createTrip(owner, "杭州", LocalDate.now(), 2);
        long footprintId = createFootprint(owner, tripId, "西湖");
        long diaryId = createDiary(owner, tripId, footprintId, "2026-05-02", "私密日记").path("id").asLong();

        mockMvc.perform(put("/api/diaries/" + diaryId)
                        .header("Authorization", intruder.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"篡改\"}"))
                .andExpect(status().isNotFound());
        mockMvc.perform(delete("/api/diaries/" + diaryId).header("Authorization", intruder.bearer()))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/diaries").header("Authorization", intruder.bearer()))
                .andExpect(jsonPath("$.pagination.total").value(0));

        // 挂别人的行程 / 别人的足迹：404，不落库
        mockMvc.perform(post("/api/diaries")
                        .header("Authorization", intruder.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tripId\":%d,\"diaryDate\":\"2026-05-02\",\"content\":\"蹭行程\"}"
                                .formatted(tripId)))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/diaries")
                        .header("Authorization", intruder.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"footprintId\":%d,\"diaryDate\":\"2026-05-02\",\"content\":\"蹭足迹\"}"
                                .formatted(footprintId)))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("日记照片：上传 → 列表/photoCount → 原图（安全头）→ 删除；越权 404")
    void diaryPhotos() throws Exception {
        Account owner = registerNew();
        Account intruder = registerNew();
        long diaryId = createDiary(owner, null, null, "2026-05-02", "有照片的日记").path("id").asLong();

        MvcResult uploaded = mockMvc.perform(multipart("/api/diaries/" + diaryId + "/photos")
                        .file(pngFile())
                        .header("Authorization", owner.bearer())
                        .contentType(MediaType.MULTIPART_FORM_DATA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.originalName").value("西湖.png"))
                .andExpect(jsonPath("$.data.contentType").value("image/png"))
                .andExpect(jsonPath("$.data.url").value(containsString("/api/diary-photos/")))
                .andReturn();
        long photoId = body(uploaded).path("data").path("id").asLong();

        mockMvc.perform(get("/api/diaries/" + diaryId + "/photos").header("Authorization", owner.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].diaryId").value(diaryId));
        mockMvc.perform(get("/api/diaries").header("Authorization", owner.bearer()))
                .andExpect(jsonPath("$.data[0].photoCount").value(1));

        mockMvc.perform(get("/api/diary-photos/" + photoId + "/raw").header("Authorization", owner.bearer()))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Cache-Control", "private, no-store"))
                .andExpect(header().string("Referrer-Policy", "no-referrer"));

        mockMvc.perform(get("/api/diaries/" + diaryId + "/photos").header("Authorization", intruder.bearer()))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/diary-photos/" + photoId + "/raw").header("Authorization", intruder.bearer()))
                .andExpect(status().isNotFound());
        mockMvc.perform(delete("/api/diary-photos/" + photoId).header("Authorization", intruder.bearer()))
                .andExpect(status().isNotFound());

        MockMultipartFile text = new MockMultipartFile("file", "note.txt", "text/plain",
                "hello".getBytes(StandardCharsets.UTF_8));
        mockMvc.perform(multipart("/api/diaries/" + diaryId + "/photos")
                        .file(text)
                        .header("Authorization", owner.bearer())
                        .contentType(MediaType.MULTIPART_FORM_DATA))
                .andExpect(status().isBadRequest());

        mockMvc.perform(delete("/api/diary-photos/" + photoId).header("Authorization", owner.bearer()))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/diary-photos/" + photoId + "/raw").header("Authorization", owner.bearer()))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/diaries/" + diaryId + "/photos").header("Authorization", owner.bearer()))
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    @Test
    @DisplayName("删行程只解绑 tripId：日记正文与照片保留，按行程过滤变空")
    void deletingTripKeepsDiaryAndOnlyUnbindsTrip() throws Exception {
        Account account = registerNew();
        long tripId = createTrip(account, "杭州", LocalDate.now().minusDays(1), 2);
        long footprintId = createFootprint(account, tripId, "西湖");
        long diaryId = createDiary(account, tripId, footprintId, "2026-05-02", "环湖一天").path("id").asLong();
        mockMvc.perform(multipart("/api/diaries/" + diaryId + "/photos")
                        .file(pngFile())
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.MULTIPART_FORM_DATA))
                .andExpect(status().isOk());

        mockMvc.perform(delete("/api/trips/" + tripId).header("Authorization", account.bearer()))
                .andExpect(status().isOk());

        MvcResult all = mockMvc.perform(get("/api/diaries").header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pagination.total").value(1))
                .andExpect(jsonPath("$.data[0].photoCount").value(1))
                .andReturn();
        JsonNode diary = body(all).path("data").get(0);
        assertThat(diary.path("tripId").isNull()).isTrue();
        assertThat(diary.path("content").asText()).isEqualTo("环湖一天");
        // 足迹不随行程删除，但它的 tripId 也已被解绑
        assertThat(diary.path("footprintId").asLong()).isEqualTo(footprintId);
        mockMvc.perform(get("/api/footprints/" + footprintId).header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.itineraryItemId").doesNotExist());
        MvcResult footprint = mockMvc.perform(get("/api/footprints/" + footprintId)
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(body(footprint).path("data").path("tripId").isNull()).isTrue();
        mockMvc.perform(get("/api/diaries").param("tripId", String.valueOf(tripId))
                        .header("Authorization", account.bearer()))
                .andExpect(jsonPath("$.pagination.total").value(0));
    }

    @Test
    @DisplayName("未登录访问日记与日记照片一律 401")
    void unauthenticatedRequestsAreRejected() throws Exception {
        mockMvc.perform(get("/api/diaries")).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/diaries")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"diaryDate\":\"2026-05-02\",\"content\":\"未登录\"}"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(put("/api/diaries/1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"未登录\"}"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(multipart("/api/diaries/1/photos")
                        .file(pngFile())
                        .contentType(MediaType.MULTIPART_FORM_DATA))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/diary-photos/1/raw")).andExpect(status().isUnauthorized());
    }
}