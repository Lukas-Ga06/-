package com.travel.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.travel.agent.entity.ItineraryItem;
import com.travel.agent.service.ItineraryService;
import com.travel.agent.support.IntegrationTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 足迹 API（P1-1）：手工 CRUD、归属隔离、完成行程项自动同步、重置撤销自动足迹、
 * from-itinerary 幂等与照片通道。
 *
 * <p>产品口径（断言钉死的是它，不是实现）：
 * <ul>
 *   <li>只有真的打了卡（COMPLETED → visitedAt）才写 {@code source=itinerary} 的足迹；
 *       计划里的地点不算到访；</li>
 *   <li>重置回未开始只删自动足迹，用户手工记的足迹必须保留；</li>
 *   <li>同一行程项重复同步仍然只有一条（唯一键 + upsert）；</li>
 *   <li>所有读写按登录用户隔离，别人的足迹/照片一律 404。</li>
 * </ul>
 */
class FootprintApiTest extends IntegrationTestSupport {

    @Autowired
    private ItineraryService itineraryService;

    private static byte[] pngBytes() {
        return new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13};
    }

    private static MockMultipartFile pngFile() {
        return new MockMultipartFile("file", "外滩.png", "image/png", pngBytes());
    }

    private long createTrip(Account account, String destination, LocalDate start, int days) throws Exception {
        String body = """
                {"name":"足迹测试行程","destination":"%s","startDate":"%s","endDate":"%s","budget":3000,"partySize":1}
                """.formatted(destination, start, start.plusDays(days - 1L));
        return body(mockMvc.perform(post("/api/trips")
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andReturn()).path("data").path("id").asLong();
    }

    private long addItem(Account account, long tripId, String title) throws Exception {
        String body = """
                {"dayIndex":1,"itemType":"attraction","title":"%s","startTime":"10:00","endTime":"12:00"}
                """.formatted(title);
        return body(mockMvc.perform(post("/api/trips/" + tripId + "/itinerary")
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andReturn()).path("data").path("id").asLong();
    }

    private JsonNode createManual(Account account, Long tripId, String placeName, String city,
                                  String visitedAt) throws Exception {
        String tripField = tripId == null ? "null" : String.valueOf(tripId);
        String body = """
                {"tripId":%s,"placeName":"%s","cityName":"%s","visitedAt":"%s"}
                """.formatted(tripField, placeName, city, visitedAt);
        return body(mockMvc.perform(post("/api/footprints")
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andReturn()).path("data");
    }

    private void setStatus(Account account, long itemId, String status) throws Exception {
        mockMvc.perform(put("/api/itinerary/" + itemId + "/status")
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"%s\"}".formatted(status)))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("手工足迹：新增 → 列表/按城市过滤 → 详情 → 修改（只覆盖传入字段）→ 删除")
    void manualFootprintCrud() throws Exception {
        Account account = registerNew();
        long tripId = createTrip(account, "上海", LocalDate.now().minusDays(2), 3);

        JsonNode created = createManual(account, tripId, "外滩", "上海", "2026-05-02T10:30:00");
        long footprintId = created.path("id").asLong();
        assertThat(created.path("source").asText()).isEqualTo("manual");
        assertThat(created.path("placeName").asText()).isEqualTo("外滩");
        assertThat(created.path("cityName").asText()).isEqualTo("上海");
        assertThat(created.path("tripId").asLong()).isEqualTo(tripId);
        assertThat(created.path("itineraryItemId").isNull()).isTrue();
        assertThat(created.path("visitedAt").asText()).startsWith("2026-05-02T10:30");
        assertThat(created.path("photoCount").asLong()).isZero();

        // 手工足迹 itinerary_item_id 为空：唯一键 (user_id, itinerary_item_id) 必须允许同一用户多条
        JsonNode second = createManual(account, null, "平江路", "苏州", "2026-05-03T09:00:00");
        assertThat(second.path("id").asLong()).isNotEqualTo(footprintId);

        // 列表：默认分页元数据 + 城市过滤；空串 city 等同于不过滤（前端清空筛选框）
        mockMvc.perform(get("/api/footprints").param("tripId", String.valueOf(tripId))
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].visitedAt", startsWith("2026-05-02T10:30")))
                .andExpect(jsonPath("$.pagination.total").value(1));
        mockMvc.perform(get("/api/footprints").param("city", "上海").header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pagination.total").value(1));
        mockMvc.perform(get("/api/footprints").param("city", "北京").header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pagination.total").value(0));
        mockMvc.perform(get("/api/footprints").param("city", "").header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pagination.total").value(2));

        mockMvc.perform(get("/api/footprints/" + footprintId).header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.placeName").value("外滩"));

        // PUT 只覆盖非 null 字段：不带 visitedAt 时到访时间保持不变
        mockMvc.perform(put("/api/footprints/" + footprintId)
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"placeName\":\"外滩（夜景）\",\"note\":\"补记\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.placeName").value("外滩（夜景）"))
                .andExpect(jsonPath("$.data.note").value("补记"))
                .andExpect(jsonPath("$.data.visitedAt", startsWith("2026-05-02T10:30")));

        // 空白地点名 400（不是 500，也不能落库）
        mockMvc.perform(put("/api/footprints/" + footprintId)
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"placeName\":\"   \"}"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(delete("/api/footprints/" + footprintId).header("Authorization", account.bearer()))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/footprints/" + footprintId).header("Authorization", account.bearer()))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("归属隔离：别人的足迹与别人的行程一律 404，列表按 user_id 隔离")
    void footprintOwnershipIsolated() throws Exception {
        Account owner = registerNew();
        Account intruder = registerNew();
        long tripId = createTrip(owner, "上海", LocalDate.now(), 2);
        long footprintId = createManual(owner, tripId, "外滩", "上海", "2026-05-02").path("id").asLong();

        mockMvc.perform(get("/api/footprints/" + footprintId).header("Authorization", intruder.bearer()))
                .andExpect(status().isNotFound());
        mockMvc.perform(put("/api/footprints/" + footprintId)
                        .header("Authorization", intruder.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"placeName\":\"篡改\"}"))
                .andExpect(status().isNotFound());
        mockMvc.perform(delete("/api/footprints/" + footprintId).header("Authorization", intruder.bearer()))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/footprints").header("Authorization", intruder.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pagination.total").value(0));

        // 挂别人的行程：404，且不会落库
        mockMvc.perform(post("/api/footprints")
                        .header("Authorization", intruder.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tripId\":%d,\"placeName\":\"蹭行程\",\"visitedAt\":\"2026-05-02\"}"
                                .formatted(tripId)))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("完成行程项自动生成 source=itinerary 足迹；重置回未开始删除自动足迹、保留手工足迹")
    void completingItemCreatesAndResetRemovesAutoFootprint() throws Exception {
        Account account = registerNew();
        long tripId = createTrip(account, "上海", LocalDate.now().minusDays(1), 2);
        long itemId = addItem(account, tripId, "上海博物馆");
        // 先手工记一条：重置状态不能把它一起删掉
        long manualId = createManual(account, tripId, "豫园", "上海", "2026-05-01T09:00:00").path("id").asLong();

        setStatus(account, itemId, "COMPLETED");

        MvcResult listAfterComplete = mockMvc.perform(get("/api/footprints")
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pagination.total").value(2))
                .andReturn();
        JsonNode auto = null;
        for (JsonNode node : body(listAfterComplete).path("data")) {
            if ("上海博物馆".equals(node.path("placeName").asText())) {
                auto = node;
            }
        }
        assertThat(auto).isNotNull();
        assertThat(auto.path("source").asText()).isEqualTo("itinerary");
        assertThat(auto.path("itineraryItemId").asLong()).isEqualTo(itemId);
        assertThat(auto.path("cityName").asText()).isEqualTo("上海");
        assertThat(auto.path("visitedAt").asText()).isNotEmpty();

        setStatus(account, itemId, "PENDING");

        MvcResult listAfterReset = mockMvc.perform(get("/api/footprints")
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pagination.total").value(1))
                .andReturn();
        JsonNode remaining = body(listAfterReset).path("data").get(0);
        assertThat(remaining.path("id").asLong()).isEqualTo(manualId);
        assertThat(remaining.path("source").asText()).isEqualTo("manual");
        assertThat(remaining.path("placeName").asText()).isEqualTo("豫园");

        // 跳过（SKIPPED）同样不产生足迹
        setStatus(account, itemId, "SKIPPED");
        mockMvc.perform(get("/api/footprints").header("Authorization", account.bearer()))
                .andExpect(jsonPath("$.pagination.total").value(1));
    }

    @Test
    @DisplayName("from-itinerary 幂等：同一行程项重复同步仍只有一条；别人的行程项 404")
    void fromItineraryIsIdempotent() throws Exception {
        Account account = registerNew();
        long tripId = createTrip(account, "杭州", LocalDate.now(), 2);
        long itemId = addItem(account, tripId, "西湖");

        MvcResult first = mockMvc.perform(post("/api/footprints/from-itinerary/" + itemId)
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.source").value("itinerary"))
                .andExpect(jsonPath("$.data.itineraryItemId").value(itemId))
                .andExpect(jsonPath("$.data.placeName").value("西湖"))
                .andExpect(jsonPath("$.data.cityName").value("杭州"))
                .andReturn();
        long footprintId = body(first).path("data").path("id").asLong();

        mockMvc.perform(post("/api/footprints/from-itinerary/" + itemId)
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(footprintId));
        mockMvc.perform(get("/api/footprints").header("Authorization", account.bearer()))
                .andExpect(jsonPath("$.pagination.total").value(1));

        // 别人的行程项不可同步（item → trip → getOwned）
        Account intruder = registerNew();
        mockMvc.perform(post("/api/footprints/from-itinerary/" + itemId)
                        .header("Authorization", intruder.bearer()))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/footprints/from-itinerary/999999")
                        .header("Authorization", account.bearer()))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("足迹照片：上传 → 列表 → 原图（安全头）→ 删除；别人的照片一律 404")
    void footprintPhotos() throws Exception {
        Account owner = registerNew();
        Account intruder = registerNew();
        long tripId = createTrip(owner, "上海", LocalDate.now(), 2);
        long footprintId = createManual(owner, tripId, "外滩", "上海", "2026-05-02T20:00:00")
                .path("id").asLong();

        MvcResult uploaded = mockMvc.perform(multipart("/api/footprints/" + footprintId + "/photos")
                        .file(pngFile())
                        .header("Authorization", owner.bearer())
                        .contentType(MediaType.MULTIPART_FORM_DATA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.originalName").value("外滩.png"))
                .andExpect(jsonPath("$.data.contentType").value("image/png"))
                .andExpect(jsonPath("$.data.url").value(containsString("/api/footprint-photos/")))
                .andReturn();
        long photoId = body(uploaded).path("data").path("id").asLong();

        mockMvc.perform(get("/api/footprints/" + footprintId + "/photos")
                        .header("Authorization", owner.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].footprintId").value(footprintId));
        // 列表的 photoCount 与照片列表一致
        mockMvc.perform(get("/api/footprints/" + footprintId).header("Authorization", owner.bearer()))
                .andExpect(jsonPath("$.data.photoCount").value(1));

        mockMvc.perform(get("/api/footprint-photos/" + photoId + "/raw")
                        .header("Authorization", owner.bearer()))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Cache-Control", "private, no-store"))
                .andExpect(header().string("Referrer-Policy", "no-referrer"));

        // 越权：列表 / 原图 / 删除全部 404
        mockMvc.perform(get("/api/footprints/" + footprintId + "/photos")
                        .header("Authorization", intruder.bearer()))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/footprint-photos/" + photoId + "/raw")
                        .header("Authorization", intruder.bearer()))
                .andExpect(status().isNotFound());
        mockMvc.perform(delete("/api/footprint-photos/" + photoId).header("Authorization", intruder.bearer()))
                .andExpect(status().isNotFound());

        // 非图片被拒绝
        MockMultipartFile text = new MockMultipartFile("file", "note.txt", "text/plain",
                "hello".getBytes(StandardCharsets.UTF_8));
        mockMvc.perform(multipart("/api/footprints/" + footprintId + "/photos")
                        .file(text)
                        .header("Authorization", owner.bearer())
                        .contentType(MediaType.MULTIPART_FORM_DATA))
                .andExpect(status().isBadRequest());

        mockMvc.perform(delete("/api/footprint-photos/" + photoId).header("Authorization", owner.bearer()))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/footprint-photos/" + photoId + "/raw")
                        .header("Authorization", owner.bearer()))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/footprints/" + footprintId + "/photos")
                        .header("Authorization", owner.bearer()))
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    @Test
    @DisplayName("删除足迹只删自己的照片元数据，关联日记保留（只解绑）")
    void deletingFootprintKeepsDiaryButUnbindsIt() throws Exception {
        Account account = registerNew();
        long tripId = createTrip(account, "上海", LocalDate.now(), 2);
        long footprintId = createManual(account, tripId, "外滩", "上海", "2026-05-02").path("id").asLong();
        mockMvc.perform(post("/api/diaries")
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(("{\"tripId\":%d,\"footprintId\":%d,"
                                + "\"diaryDate\":\"2026-05-02\",\"content\":\"在外滩看夜景\"}")
                                .formatted(tripId, footprintId)))
                .andExpect(status().isOk());

        mockMvc.perform(delete("/api/footprints/" + footprintId).header("Authorization", account.bearer()))
                .andExpect(status().isOk());

        MvcResult diaries = mockMvc.perform(get("/api/diaries").header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pagination.total").value(1))
                .andReturn();
        JsonNode diary = body(diaries).path("data").get(0);
        assertThat(diary.path("footprintId").isNull()).isTrue();
        assertThat(diary.path("tripId").asLong()).isEqualTo(tripId);
        assertThat(diary.path("content").asText()).isEqualTo("在外滩看夜景");
    }

    @Test
    @DisplayName("撤销链 replaceAll：取消完成后自动足迹被回收，手工足迹保留")
    void replaceAllReconcilesAutoFootprint() throws Exception {
        Account account = registerNew();
        long tripId = createTrip(account, "上海", LocalDate.now().minusDays(1), 2);
        long itemId = addItem(account, tripId, "上海博物馆");
        long manualId = createManual(account, tripId, "豫园", "上海", "2026-05-01T09:00:00")
                .path("id").asLong();
        setStatus(account, itemId, "COMPLETED");

        // 模拟撤销：整表替换成同一个条目的 PENDING 快照（不走逐条状态接口）
        ItineraryItem pending = ItineraryItem.builder()
                .id(itemId)
                .tripId(tripId)
                .dayIndex(1)
                .itemType("attraction")
                .title("上海博物馆")
                .status(ItineraryItem.STATUS_PENDING)
                .build();
        itineraryService.replaceAll(tripId, List.of(pending));

        MvcResult afterUndo = mockMvc.perform(get("/api/footprints")
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pagination.total").value(1))
                .andReturn();
        JsonNode remaining = body(afterUndo).path("data").get(0);
        assertThat(remaining.path("id").asLong()).isEqualTo(manualId);
        assertThat(remaining.path("source").asText()).isEqualTo("manual");
    }

    @Test
    @DisplayName("删除已完成行程项：自动足迹一并删除，不留悬空 itineraryItemId")
    void deletingCompletedItemRemovesAutoFootprint() throws Exception {
        Account account = registerNew();
        long tripId = createTrip(account, "杭州", LocalDate.now(), 2);
        long itemId = addItem(account, tripId, "灵隐寺");
        setStatus(account, itemId, "COMPLETED");

        mockMvc.perform(delete("/api/itinerary/" + itemId)
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/footprints").header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pagination.total").value(0));
    }

    @Test
    @DisplayName("未登录访问足迹与照片一律 401")
    void unauthenticatedRequestsAreRejected() throws Exception {
        mockMvc.perform(get("/api/footprints")).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/footprints")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"placeName\":\"外滩\"}"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/footprints/1")).andExpect(status().isUnauthorized());
        mockMvc.perform(multipart("/api/footprints/1/photos")
                        .file(pngFile())
                        .contentType(MediaType.MULTIPART_FORM_DATA))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/footprint-photos/1/raw")).andExpect(status().isUnauthorized());
    }
}