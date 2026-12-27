package com.travel.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.travel.agent.support.IntegrationTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 足迹导入导出（M5）：JSON 快照 / xlsx 表格、dryrun / skip / overwrite 三种语义与跨账号拒绝。
 *
 * <p>固定的是产品语义，不是实现：
 * <ul>
 *   <li>JSON 只接受本人导出（username 不符 403）；xlsx 无来源身份但 tripId 逐行校验归属；</li>
 *   <li>dryrun 不写库；skip 逐行容错并保留旧行；overwrite 先整体校验，任何失败不写任何数据；</li>
 *   <li>匹配键是「到访时间 + 城市 + 地点」，overwrite 整行替换，skip 只跳过；</li>
 *   <li>导出含照片元数据（storage key）但不含二进制，导入不还原照片。</li>
 * </ul>
 */
class FootprintTransferApiTest extends IntegrationTestSupport {

    private final ObjectMapper mapper = new ObjectMapper();

    private byte[] pngOf() throws IOException {
        BufferedImage image = new BufferedImage(32, 32, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setColor(Color.CYAN);
            graphics.fillRect(0, 0, 32, 32);
        } finally {
            graphics.dispose();
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    private JsonNode create(Account account, String json) throws Exception {
        return body(mockMvc.perform(post("/api/footprints")
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json))
                .andExpect(status().isOk())
                .andReturn()).path("data");
    }

    private byte[] export(Account account, String format) throws Exception {
        MvcResult result = mockMvc.perform(get("/api/footprints/export")
                        .param("format", format)
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andReturn();
        return result.getResponse().getContentAsByteArray();
    }

    private JsonNode importFile(Account account, byte[] bytes, String filename, String mode)
            throws Exception {
        MvcResult result = mockMvc.perform(multipart("/api/footprints/import")
                        .file(new MockMultipartFile("file", filename, MediaType.APPLICATION_OCTET_STREAM_VALUE, bytes))
                        .param("mode", mode)
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andReturn();
        return body(result).path("data");
    }

    private int footprintCount(Account account) throws Exception {
        return body(mockMvc.perform(get("/api/footprints")
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andReturn()).path("data").size();
    }

    private void seed(Account account) throws Exception {
        create(account, """
                {"placeName":"故宫","cityName":"北京","province":"北京市","district":"东城区",
                 "latitude":39.9163,"longitude":116.3972,"visitedAt":"2024-05-01T09:00:00",
                 "transportMode":"train","companions":1,"stayDays":2,"perCapitaCost":1200.50,
                 "note":"第一次来北京","tags":["亲子","第一次"]}
                """);
        create(account, """
                {"placeName":"外滩","cityName":"上海","province":"上海市",
                 "visitedAt":"2025-06-01","transportMode":"flight"}
                """);
    }

    @Test
    @DisplayName("JSON 导出：完整快照含字段/标签/照片元数据，附件头正确")
    void exportsJsonSnapshot() throws Exception {
        Account account = registerNew();
        seed(account);
        JsonNode list = body(mockMvc.perform(get("/api/footprints")
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andReturn()).path("data");
        long id = 0;
        for (JsonNode item : list) {
            if ("故宫".equals(item.path("placeName").asText())) {
                id = item.path("id").asLong();
            }
        }
        assertThat(id).isPositive();
        // 给其中一条挂照片，验证导出只给元数据（storageKey），不给二进制
        mockMvc.perform(multipart("/api/footprints/" + id + "/photos")
                        .file(new MockMultipartFile("file", "a.png", "image/png", pngOf()))
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk());

        MvcResult result = mockMvc.perform(get("/api/footprints/export")
                        .param("format", "json")
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition",
                        org.hamcrest.Matchers.containsString("footprints-")))
                .andReturn();

        JsonNode bundle = mapper.readTree(result.getResponse().getContentAsByteArray());
        assertThat(bundle.path("formatVersion").asInt()).isEqualTo(1);
        assertThat(bundle.path("username").asText()).isEqualTo(account.username());
        assertThat(bundle.path("count").asInt()).isEqualTo(2);
        JsonNode row = bundle.path("footprints").get(0);
        assertThat(row.path("placeName").asText()).isEqualTo("故宫");
        assertThat(row.path("province").asText()).isEqualTo("北京市");
        assertThat(row.path("stayDays").asInt()).isEqualTo(2);
        assertThat(row.path("tags").size()).isEqualTo(2);
        assertThat(row.path("photos").size()).isEqualTo(1);
        assertThat(row.path("photos").get(0).path("storageKey").asText()).isNotBlank();
        assertThat(row.has("id")).isFalse();
    }

    @Test
    @DisplayName("跨账号：JSON 导出导入别人账号 403；xlsx 无身份但只写当前账号")
    void rejectsCrossAccountJsonAndKeepsXlsxScoped() throws Exception {
        Account owner = registerNew();
        seed(owner);
        byte[] json = export(owner, "json");
        Account other = registerNew();

        mockMvc.perform(multipart("/api/footprints/import")
                        .file(new MockMultipartFile("file", "mine.json", "application/json", json))
                        .param("mode", "skip")
                        .header("Authorization", other.bearer()))
                .andExpect(status().isForbidden());

        byte[] xlsx = export(owner, "xlsx");
        JsonNode report = importFile(other, xlsx, "footprints.xlsx", "skip");
        assertThat(report.path("created").asInt()).isEqualTo(2);
        assertThat(footprintCount(other)).isEqualTo(2);
        assertThat(footprintCount(owner)).isEqualTo(2);
    }

    @Test
    @DisplayName("dryrun 不写库；skip 保留旧行；overwrite 整行替换")
    void dryrunSkipOverwriteSemantics() throws Exception {
        Account account = registerNew();
        seed(account);
        ObjectNode bundle = (ObjectNode) mapper.readTree(export(account, "json"));
        ArrayNode rows = (ArrayNode) bundle.get("footprints");
        // 已存在的一条改备注，并追加一条新足迹
        ((ObjectNode) rows.get(0)).put("note", "被覆盖的备注");
        ObjectNode added = rows.get(0).deepCopy();
        added.put("placeName", "新地点");
        added.put("visitedAt", "2027-01-01T10:00:00");
        rows.add(added);
        byte[] edited = mapper.writeValueAsBytes(bundle);

        JsonNode dryrun = importFile(account, edited, "footprints.json", "dryrun");
        assertThat(dryrun.path("dryRun").asBoolean()).isTrue();
        assertThat(dryrun.path("created").asInt()).isEqualTo(1);
        assertThat(dryrun.path("skipped").asInt()).isEqualTo(2);
        assertThat(footprintCount(account)).isEqualTo(2);
        assertThat(firstNote(account)).isNotEqualTo("被覆盖的备注");

        JsonNode skip = importFile(account, edited, "footprints.json", "skip");
        assertThat(skip.path("created").asInt()).isEqualTo(1);
        assertThat(skip.path("skipped").asInt()).isEqualTo(2);
        assertThat(footprintCount(account)).isEqualTo(3);
        assertThat(firstNote(account)).isNotEqualTo("被覆盖的备注");

        JsonNode overwrite = importFile(account, edited, "footprints.json", "overwrite");
        assertThat(overwrite.path("updated").asInt()).isEqualTo(3);
        assertThat(overwrite.path("created").asInt()).isZero();
        assertThat(footprintCount(account)).isEqualTo(3);
        assertThat(firstNote(account)).isEqualTo("被覆盖的备注");
    }

    @Test
    @DisplayName("skip 逐行容错：非法行进 errors，合法行照常导入")
    void skipReportsRowErrors() throws Exception {
        Account owner = registerNew();
        seed(owner);
        ObjectNode bundle = (ObjectNode) mapper.readTree(export(owner, "json"));
        ArrayNode rows = (ArrayNode) bundle.get("footprints");
        ((ObjectNode) rows.get(0)).put("province", "火星省");
        ObjectNode valid = rows.get(0).deepCopy();
        valid.put("placeName", "有效地点");
        valid.put("province", "浙江省");
        valid.put("visitedAt", "2027-02-01");
        rows.add(valid);
        bundle.put("count", rows.size());
        byte[] edited = mapper.writeValueAsBytes(bundle);

        JsonNode report = importFile(owner, edited, "footprints.json", "skip");
        assertThat(report.path("errors").size()).isEqualTo(1);
        assertThat(report.path("errors").get(0).path("row").asInt()).isEqualTo(1);
        assertThat(report.path("created").asInt()).isEqualTo(1);
        assertThat(report.path("skipped").asInt()).isEqualTo(1);
        assertThat(footprintCount(owner)).isEqualTo(3);
    }

    @Test
    @DisplayName("overwrite 整体回滚：任意一行非法 → 400 且不写任何数据")
    void overwriteRollsBackOnAnyError() throws Exception {
        Account account = registerNew();
        seed(account);
        ObjectNode bundle = (ObjectNode) mapper.readTree(export(account, "json"));
        ArrayNode rows = (ArrayNode) bundle.get("footprints");
        ObjectNode invalid = ((ObjectNode) rows.get(0)).deepCopy();
        invalid.put("placeName", "非法地点");
        invalid.put("province", "火星省");
        rows.add(invalid);
        byte[] edited = mapper.writeValueAsBytes(bundle);

        mockMvc.perform(multipart("/api/footprints/import")
                        .file(new MockMultipartFile("file", "bad.json", "application/json", edited))
                        .param("mode", "overwrite")
                        .header("Authorization", account.bearer()))
                .andExpect(status().isBadRequest());
        assertThat(footprintCount(account)).isEqualTo(2);
    }

    @Test
    void databaseFailureRollsBackOverwriteAndSkipPreservesOnlySuccessfulRows() throws Exception {
        Account account = registerNew();
        ObjectNode bundle = (ObjectNode) mapper.readTree(export(account, "json"));
        ArrayNode rows = bundle.putArray("footprints");
        rows.addObject().put("placeName", "有效地点").put("visitedAt", "2026-12-01").putArray("tags").add("保留");
        ObjectNode invalid = rows.addObject().put("placeName", "写入失败").put("visitedAt", "2026-12-02");
        invalid.put("perCapitaCost", new BigDecimal("1000000000000.00")).putArray("tags").add("失败标签");
        byte[] file = mapper.writeValueAsBytes(bundle);

        assertThat(importFile(account, file, "footprints.json", "dryrun").path("created").asInt()).isEqualTo(2);
        assertThat(tagNames(account)).isEmpty();

        mockMvc.perform(multipart("/api/footprints/import")
                        .file(new MockMultipartFile("file", "bad.json", "application/json", file))
                        .param("mode", "overwrite")
                        .header("Authorization", account.bearer()))
                .andExpect(status().isBadRequest());
        assertThat(footprintCount(account)).isZero();
        assertThat(tagNames(account)).isEmpty();

        JsonNode skip = importFile(account, file, "footprints.json", "skip");
        assertThat(skip.path("created").asInt()).isEqualTo(1);
        assertThat(skip.at("/errors/0/row").asInt()).isEqualTo(2);
        assertThat(footprintCount(account)).isEqualTo(1);
        assertThat(tagNames(account).get(0).path("name").asText()).isEqualTo("保留");
        assertThat(tagNames(account).size()).isEqualTo(1);
    }

    @Test
    void overwriteHandlesRepeatedRowsInFileOrderAndReusesTagSpelling() throws Exception {
        Account account = registerNew();
        ObjectNode bundle = (ObjectNode) mapper.readTree(export(account, "json"));
        ArrayNode rows = bundle.putArray("footprints");
        ObjectNode first = rows.addObject().put("placeName", "同一地点").put("visitedAt", "2026-12-01");
        first.put("note", "第一条").putArray("tags").add("Trip").add("旧标签");
        ObjectNode second = first.deepCopy().put("note", "第二条");
        second.putArray("tags").add("trip");
        rows.add(second);

        JsonNode result = importFile(account, mapper.writeValueAsBytes(bundle), "footprints.json", "overwrite");
        assertThat(result.path("created").asInt()).isEqualTo(1);
        assertThat(result.path("updated").asInt()).isEqualTo(1);
        JsonNode saved = mapper.readTree(export(account, "json")).at("/footprints/0");
        assertThat(saved.path("note").asText()).isEqualTo("第二条");
        assertThat(saved.path("tags").size()).isEqualTo(1);
        assertThat(saved.at("/tags/0").asText()).isEqualTo("Trip");
    }

    @Test
    void concurrentSkipImportsBindTagsOnlyToTheWinningFootprint() throws Exception {
        Account account = registerNew();
        ObjectNode first = (ObjectNode) mapper.readTree(export(account, "json"));
        first.putArray("footprints").addObject().put("placeName", "同一地点")
                .put("visitedAt", "2026-12-01").putArray("tags").add("甲");
        ObjectNode second = first.deepCopy();
        ((ObjectNode) second.at("/footprints/0")).putArray("tags").add("乙");
        byte[] fileA = mapper.writeValueAsBytes(first);
        byte[] fileB = mapper.writeValueAsBytes(second);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService callers = Executors.newFixedThreadPool(2);
        try {
            Future<JsonNode> a = callers.submit(() -> {
                start.await();
                return importFile(account, fileA, "a.json", "skip");
            });
            Future<JsonNode> b = callers.submit(() -> {
                start.await();
                return importFile(account, fileB, "b.json", "skip");
            });
            start.countDown();
            JsonNode resultA = a.get(15, TimeUnit.SECONDS);
            JsonNode resultB = b.get(15, TimeUnit.SECONDS);
            assertThat(resultA.path("created").asInt() + resultB.path("created").asInt()).isEqualTo(1);
            assertThat(resultA.path("skipped").asInt() + resultB.path("skipped").asInt()).isEqualTo(1);
            String winningTag = resultA.path("created").asInt() == 1 ? "甲" : "乙";
            JsonNode saved = mapper.readTree(export(account, "json")).path("footprints");
            assertThat(saved.size()).isEqualTo(1);
            assertThat(saved.at("/0/tags/0").asText()).isEqualTo(winningTag);
            assertThat(tagNames(account).size()).isEqualTo(1);
        } finally {
            callers.shutdownNow();
        }
    }

    private JsonNode tagNames(Account account) throws Exception {
        return body(mockMvc.perform(get("/api/tags").header("Authorization", account.bearer()))
                .andExpect(status().isOk()).andReturn()).path("data");
    }

    @Test
    @DisplayName("参数与文件校验：未知 format/mode/扩展名、空文件、未登录")
    void validatesInputs() throws Exception {
        Account account = registerNew();
        mockMvc.perform(get("/api/footprints/export?format=csv")
                        .header("Authorization", account.bearer()))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/footprints/export")).andExpect(status().isUnauthorized());

        byte[] json = mapper.writeValueAsBytes(
                mapper.createObjectNode().put("formatVersion", 1).set("footprints", mapper.createArrayNode()));
        mockMvc.perform(multipart("/api/footprints/import")
                        .file(new MockMultipartFile("file", "a.txt", MediaType.TEXT_PLAIN_VALUE, "x".getBytes(StandardCharsets.UTF_8)))
                        .param("mode", "skip")
                        .header("Authorization", account.bearer()))
                .andExpect(status().isBadRequest());
        mockMvc.perform(multipart("/api/footprints/import")
                        .file(new MockMultipartFile("file", "a.json", "application/json", json))
                        .param("mode", "merge")
                        .header("Authorization", account.bearer()))
                .andExpect(status().isBadRequest());
        mockMvc.perform(multipart("/api/footprints/import")
                        .file(new MockMultipartFile("file", "a.json", "application/json", new byte[0]))
                        .param("mode", "skip")
                        .header("Authorization", account.bearer()))
                .andExpect(status().isBadRequest());
        mockMvc.perform(multipart("/api/footprints/import")
                        .file(new MockMultipartFile("file", "a.json", "application/json", json))
                        .param("mode", "skip"))
                .andExpect(status().isUnauthorized());
    }

    private String firstNote(Account account) throws Exception {
        JsonNode rows = body(mockMvc.perform(get("/api/footprints")
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andReturn()).path("data");
        for (JsonNode row : rows) {
            if ("故宫".equals(row.path("placeName").asText())) {
                return row.path("note").asText();
            }
        }
        return "";
    }
}
