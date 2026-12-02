package com.travel.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.travel.agent.entity.Footprint;
import com.travel.agent.entity.FootprintPhoto;
import com.travel.agent.entity.ItineraryItem;
import com.travel.agent.repository.FootprintPhotoRepository;
import com.travel.agent.repository.FootprintRepository;
import com.travel.agent.service.ItineraryService;
import com.travel.agent.service.PhotoStore;
import com.travel.agent.support.IntegrationTestSupport;
import com.travel.agent.util.PhotoImages;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MvcResult;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.nullValue;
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
 * from-itinerary 幂等与照片通道；批次二的 V38 扩展字段（province / district / stayDays /
 * companions / transportMode / perCapitaCost）、按省筛选与 {@code /api/footprints/years} 年度聚合。
 *
 * <p>产品口径（断言钉死的是它，不是实现）：
 * <ul>
 *   <li>只有真的打了卡（COMPLETED → visitedAt）才写 {@code source=itinerary} 的足迹；
 *       计划里的地点不算到访；</li>
 *   <li>重置回未开始只删自动足迹，用户手工记的足迹必须保留；</li>
 *   <li>同一行程项重复同步仍然只有一条（唯一键 + upsert）；</li>
 *   <li>所有读写按登录用户隔离，别人的足迹/照片一律 404；</li>
 *   <li>六个扩展字段全部可空：NULL = 未填，0 是合法值（独自出行的 {@code companions=0}）；
 *       行程同步写 {@code companions}（partySize - 1，不含本人），并按城市白名单补空着的
 *       province；用户填过的 province 在重新同步后必须保留；</li>
 *   <li>手工新增未传 province 时同样按城市白名单补（显式合法值优先）；修改接口不补——
 *       用户把省份清空就是明确表示「不知道」；</li>
 *   <li>province / transportMode 的成员资格在服务层校验：非法取值 400 且不落库；
 *       存量行（六个新字段全 NULL）照常可读，但不被任何省份筛选命中。</li>
 * </ul>
 */
@TestPropertySource(properties = "travel.photos.max-bytes-per-user=20971520")
class FootprintApiTest extends IntegrationTestSupport {

    @Autowired
    private ItineraryService itineraryService;

    @Autowired
    private FootprintPhotoRepository footprintPhotoRepository;

    @Autowired
    private FootprintRepository footprintRepository;

    @Autowired
    private PhotoStore photoStore;

    private static byte[] pngBytes() {
        return new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13};
    }

    private static MockMultipartFile pngFile() {
        return new MockMultipartFile("file", "外滩.png", "image/png", pngBytes());
    }

    /** 生成一张可解码的 JPEG（渐变填充，压缩后体积远小于尺寸对应的裸字节） */
    private static byte[] jpegOf(int width, int height) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setPaint(new GradientPaint(0, 0, Color.RED, width, height, Color.BLUE));
            graphics.fillRect(0, 0, width, height);
        } finally {
            graphics.dispose();
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "jpg", out);
        return out.toByteArray();
    }

    /**
     * 给 JPEG 注入 EXIF Orientation（1-8）：SOI 之后插一条 APP1（Exif\0\0 + 只含 Orientation 的 IFD0）。
     * 手机竖拍常写 6/8，解码器只读像素，不解释方向——服务端必须自己转。
     */
    private static byte[] withExifOrientation(byte[] jpeg, int orientation) {
        byte[] tiff = {
                'I', 'I', 42, 0,             // 小端 TIFF 头 + 42
                8, 0, 0, 0,                  // IFD0 偏移 = 8
                1, 0,                        // 1 个条目
                0x12, 0x01,                  // tag 0x0112 Orientation
                3, 0,                        // type = SHORT
                1, 0, 0, 0,                  // count = 1
                (byte) orientation, 0, 0, 0, // value（SHORT 只占前两字节）
                0, 0, 0, 0                   // 下一个 IFD = 无
        };
        int payload = 6 + tiff.length;
        byte[] app1 = new byte[4 + payload];
        app1[0] = (byte) 0xFF;
        app1[1] = (byte) 0xE1;
        app1[2] = (byte) ((payload + 2) >> 8);
        app1[3] = (byte) (payload + 2);
        app1[4] = 'E';
        app1[5] = 'x';
        app1[6] = 'i';
        app1[7] = 'f';
        app1[8] = 0;
        app1[9] = 0;
        System.arraycopy(tiff, 0, app1, 10, tiff.length);
        byte[] out = new byte[jpeg.length + app1.length];
        out[0] = jpeg[0];
        out[1] = jpeg[1];
        System.arraycopy(app1, 0, out, 2, app1.length);
        System.arraycopy(jpeg, 2, out, 2 + app1.length, jpeg.length - 2);
        return out;
    }

    private BufferedImage readStored(String storedName) throws IOException {
        try (InputStream in = photoStore.read(storedName).getInputStream()) {
            return ImageIO.read(in);
        }
    }

    private MockMultipartFile jpegFile(String name, byte[] content) {
        return new MockMultipartFile("file", name, "image/jpeg", content);
    }

    private long uploadPhoto(Account account, long footprintId, MockMultipartFile file) throws Exception {
        return body(mockMvc.perform(multipart("/api/footprints/" + footprintId + "/photos")
                        .file(file)
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.MULTIPART_FORM_DATA))
                .andExpect(status().isOk())
                .andReturn()).path("data").path("id").asLong();
    }

    private long createTrip(Account account, String destination, LocalDate start, int days) throws Exception {
        return createTrip(account, destination, start, days, 1);
    }

    private long createTrip(Account account, String destination, LocalDate start, int days, int partySize)
            throws Exception {
        String body = """
                {"name":"足迹测试行程","destination":"%s","startDate":"%s","endDate":"%s","budget":3000,"partySize":%d}
                """.formatted(destination, start, start.plusDays(days - 1L), partySize);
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

    /** 直接用请求体建足迹（V38 扩展字段的用例需要任意组合，不走只带四个字段的 createManual） */
    private JsonNode createFull(Account account, String json) throws Exception {
        return body(mockMvc.perform(post("/api/footprints")
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json))
                .andExpect(status().isOk())
                .andReturn()).path("data");
    }

    /** 从列表里按地点名找一条足迹（自动同步的 id 不在响应里，只能按地点名定位） */
    private JsonNode footprintByPlace(Account account, String placeName) throws Exception {
        MvcResult result = mockMvc.perform(get("/api/footprints")
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andReturn();
        for (JsonNode node : body(result).path("data")) {
            if (placeName.equals(node.path("placeName").asText())) {
                return node;
            }
        }
        throw new AssertionError("列表里找不到足迹: " + placeName);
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
    @DisplayName("年份/关键词筛选：year 按到访年份、keyword 匹配地点/城市/备注，可与 tripId/city 组合")
    void yearAndKeywordFilters() throws Exception {
        Account account = registerNew();
        long tripId = createTrip(account, "成都", LocalDate.now(), 2);
        long oldOne = createManual(account, tripId, "宽窄巷子", "成都", "2024-05-01T09:00:00")
                .path("id").asLong();
        long westLake = createManual(account, null, "西湖", "杭州", "2025-03-02T09:00:00")
                .path("id").asLong();
        mockMvc.perform(put("/api/footprints/" + westLake)
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"note\":\"West Lake 断桥残雪\"}"))
                .andExpect(status().isOk());
        createManual(account, null, "外滩", "上海", "2026-01-02T09:00:00");

        mockMvc.perform(get("/api/footprints").param("year", "2025")
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pagination.total").value(1))
                .andExpect(jsonPath("$.data[0].id").value(westLake));
        mockMvc.perform(get("/api/footprints").param("year", "2024")
                        .param("tripId", String.valueOf(tripId))
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pagination.total").value(1))
                .andExpect(jsonPath("$.data[0].id").value(oldOne));
        mockMvc.perform(get("/api/footprints").param("year", "2024").param("city", "杭州")
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pagination.total").value(0));
        // 越界年份按「没有命中」处理：筛选参数写错不打成 5xx
        mockMvc.perform(get("/api/footprints").param("year", "0")
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pagination.total").value(0));

        // keyword：地点名 / 城市 / 备注三处包含匹配；大小写不敏感
        mockMvc.perform(get("/api/footprints").param("keyword", "外滩")
                        .header("Authorization", account.bearer()))
                .andExpect(jsonPath("$.pagination.total").value(1));
        mockMvc.perform(get("/api/footprints").param("keyword", "杭州")
                        .header("Authorization", account.bearer()))
                .andExpect(jsonPath("$.pagination.total").value(1));
        mockMvc.perform(get("/api/footprints").param("keyword", "west")
                        .header("Authorization", account.bearer()))
                .andExpect(jsonPath("$.pagination.total").value(1))
                .andExpect(jsonPath("$.data[0].id").value(westLake));
        mockMvc.perform(get("/api/footprints").param("keyword", "西湖").param("year", "2024")
                        .header("Authorization", account.bearer()))
                .andExpect(jsonPath("$.pagination.total").value(0));

        // LIKE 通配符按字面匹配：用户输入的 % / _ 不能放大结果
        mockMvc.perform(get("/api/footprints").param("keyword", "%")
                        .header("Authorization", account.bearer()))
                .andExpect(jsonPath("$.pagination.total").value(0));
        mockMvc.perform(get("/api/footprints").param("keyword", "_")
                        .header("Authorization", account.bearer()))
                .andExpect(jsonPath("$.pagination.total").value(0));
        // 空白关键词等同不过滤（前端清空筛选框）
        mockMvc.perform(get("/api/footprints").param("keyword", "   ")
                        .header("Authorization", account.bearer()))
                .andExpect(jsonPath("$.pagination.total").value(3));
    }

    @Test
    @DisplayName("V38 扩展字段：六项创建后逐字段回读；PUT 只覆盖传入项（companions=0 写入 0、空白字符串清空）")
    void extendedFieldsCreateAndPartialUpdate() throws Exception {
        Account account = registerNew();
        MvcResult created = mockMvc.perform(post("/api/footprints")
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"placeName":"西湖","cityName":"杭州","visitedAt":"2026-04-05T09:00:00",
                                 "province":"浙江省","district":"西湖区","stayDays":2,
                                 "companions":3,"transportMode":"train","perCapitaCost":123.45}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.province").value("浙江省"))
                .andExpect(jsonPath("$.data.district").value("西湖区"))
                .andExpect(jsonPath("$.data.stayDays").value(2))
                .andExpect(jsonPath("$.data.companions").value(3))
                .andExpect(jsonPath("$.data.transportMode").value("train"))
                .andExpect(jsonPath("$.data.perCapitaCost").value(123.45))
                .andReturn();
        long footprintId = body(created).path("data").path("id").asLong();

        // 详情与创建响应逐字段一致（perCapitaCost 是数字，不是字符串）
        mockMvc.perform(get("/api/footprints/" + footprintId).header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.province").value("浙江省"))
                .andExpect(jsonPath("$.data.district").value("西湖区"))
                .andExpect(jsonPath("$.data.stayDays").value(2))
                .andExpect(jsonPath("$.data.companions").value(3))
                .andExpect(jsonPath("$.data.transportMode").value("train"))
                .andExpect(jsonPath("$.data.perCapitaCost").value(123.45));

        // 只传 companions=0：其余五项保持原值，companions 必须真的写进 0（0 是「独自出行」，不是未填）
        mockMvc.perform(put("/api/footprints/" + footprintId)
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"companions\":0}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.companions").value(0))
                .andExpect(jsonPath("$.data.province").value("浙江省"))
                .andExpect(jsonPath("$.data.district").value("西湖区"))
                .andExpect(jsonPath("$.data.stayDays").value(2))
                .andExpect(jsonPath("$.data.transportMode").value("train"))
                .andExpect(jsonPath("$.data.perCapitaCost").value(123.45));

        // 字符串字段传空串 / 空白 = 清空（置 null），其它字段不受影响
        mockMvc.perform(put("/api/footprints/" + footprintId)
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"province\":\"\",\"transportMode\":\"   \"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.province").value(nullValue()))
                .andExpect(jsonPath("$.data.transportMode").value(nullValue()))
                .andExpect(jsonPath("$.data.district").value("西湖区"))
                .andExpect(jsonPath("$.data.companions").value(0))
                .andExpect(jsonPath("$.data.stayDays").value(2));
        mockMvc.perform(get("/api/footprints/" + footprintId).header("Authorization", account.bearer()))
                .andExpect(jsonPath("$.data.province").value(nullValue()))
                .andExpect(jsonPath("$.data.transportMode").value(nullValue()));
    }

    @Test
    @DisplayName("扩展字段非法值一律 400 且不落库：province/transportMode 成员、stayDays<1、companions<0、perCapitaCost<0")
    void invalidExtendedFieldsAreRejected() throws Exception {
        Account account = registerNew();
        long footprintId = createFull(account, """
                {"placeName":"外滩","visitedAt":"2026-05-02","province":"上海市","transportMode":"walk"}
                """).path("id").asLong();

        List<String> badBodies = List.of(
                // province 只收 34 个全称：「浙江」「上海」这类简称都是 400（不是悄悄存进去）
                "{\"placeName\":\"甲\",\"province\":\"浙江\"}",
                "{\"placeName\":\"乙\",\"province\":\"上海\"}",
                "{\"placeName\":\"丙\",\"transportMode\":\"plane\"}",
                "{\"placeName\":\"丁\",\"stayDays\":0}",
                "{\"placeName\":\"戊\",\"companions\":-1}",
                "{\"placeName\":\"己\",\"perCapitaCost\":-0.01}");
        for (String bad : badBodies) {
            mockMvc.perform(post("/api/footprints")
                            .header("Authorization", account.bearer())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(bad))
                    .andExpect(status().isBadRequest());
        }
        // 六次非法请求一条都没落库
        mockMvc.perform(get("/api/footprints").header("Authorization", account.bearer()))
                .andExpect(jsonPath("$.pagination.total").value(1));

        // PUT 同样拦：非法值不写库，原值不变
        mockMvc.perform(put("/api/footprints/" + footprintId)
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"province\":\"浙江\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(put("/api/footprints/" + footprintId)
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"transportMode\":\"plane\"}"))
                .andExpect(status().isBadRequest());
        for (String bad : List.of("{\"stayDays\":0}", "{\"companions\":-1}", "{\"perCapitaCost\":-0.01}")) {
            mockMvc.perform(put("/api/footprints/" + footprintId)
                            .header("Authorization", account.bearer())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(bad))
                    .andExpect(status().isBadRequest());
        }
        mockMvc.perform(get("/api/footprints/" + footprintId).header("Authorization", account.bearer()))
                .andExpect(jsonPath("$.data.province").value("上海市"))
                .andExpect(jsonPath("$.data.transportMode").value("walk"))
                .andExpect(jsonPath("$.data.stayDays").value(nullValue()))
                .andExpect(jsonPath("$.data.companions").value(nullValue()))
                .andExpect(jsonPath("$.data.perCapitaCost").value(nullValue()));
    }

    @Test
    @DisplayName("province 筛选：等值命中、空白等同不过滤、可与 year/keyword 组合；无省份的存量行不命中")
    void provinceFilterAndCombinations() throws Exception {
        Account account = registerNew();
        long hangzhou = createFull(account, """
                {"placeName":"西湖","cityName":"杭州","visitedAt":"2025-03-02T09:00:00",
                 "province":"浙江省","note":"West Lake 断桥残雪"}
                """).path("id").asLong();
        long ningbo = createFull(account, """
                {"placeName":"东钱湖","cityName":"宁波","visitedAt":"2026-04-01T09:00:00","province":"浙江省"}
                """).path("id").asLong();
        long xiamen = createFull(account, """
                {"placeName":"鼓浪屿","cityName":"厦门","visitedAt":"2025-10-02T09:00:00","province":"福建省"}
                """).path("id").asLong();
        // 没有 province 的存量式记录（城市不在白名单，补不出省份）：任何省份筛选都不该命中它
        createManual(account, null, "老地方", "古镇", "2025-05-01T09:00:00");

        // 省份等值命中：浙江两条，按到访时间倒序
        mockMvc.perform(get("/api/footprints").param("province", "浙江省")
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pagination.total").value(2))
                .andExpect(jsonPath("$.data[0].id").value(ningbo))
                .andExpect(jsonPath("$.data[1].id").value(hangzhou));
        mockMvc.perform(get("/api/footprints").param("province", "福建省")
                        .header("Authorization", account.bearer()))
                .andExpect(jsonPath("$.pagination.total").value(1))
                .andExpect(jsonPath("$.data[0].id").value(xiamen));

        // province × year
        mockMvc.perform(get("/api/footprints").param("province", "浙江省").param("year", "2025")
                        .header("Authorization", account.bearer()))
                .andExpect(jsonPath("$.pagination.total").value(1))
                .andExpect(jsonPath("$.data[0].id").value(hangzhou));
        // province × keyword（大小写不敏感）
        mockMvc.perform(get("/api/footprints").param("province", "浙江省").param("keyword", "west")
                        .header("Authorization", account.bearer()))
                .andExpect(jsonPath("$.pagination.total").value(1))
                .andExpect(jsonPath("$.data[0].id").value(hangzhou));
        // 三者组合
        mockMvc.perform(get("/api/footprints").param("province", "浙江省").param("year", "2025")
                        .param("keyword", "西湖").header("Authorization", account.bearer()))
                .andExpect(jsonPath("$.pagination.total").value(1))
                .andExpect(jsonPath("$.data[0].id").value(hangzhou));
        mockMvc.perform(get("/api/footprints").param("province", "福建省").param("year", "2025")
                        .param("keyword", "西湖").header("Authorization", account.bearer()))
                .andExpect(jsonPath("$.pagination.total").value(0));

        // 空白省份等同不过滤（前端清空筛选框）；非全称字面量按无命中处理，不打成 5xx
        mockMvc.perform(get("/api/footprints").param("province", "   ")
                        .header("Authorization", account.bearer()))
                .andExpect(jsonPath("$.pagination.total").value(4));
        mockMvc.perform(get("/api/footprints").param("province", "浙江")
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pagination.total").value(0));
    }

    @Test
    @DisplayName("行程同步写 companions（partySize-1，不含本人）并按城市补空省份：其余四项为 null；独自出行写 0")
    void itinerarySyncWritesCompanionsAndProvinceOnly() throws Exception {
        Account account = registerNew();
        long tripId = createTrip(account, "成都", LocalDate.now(), 2, 3);
        long itemId = addItem(account, tripId, "宽窄巷子");
        setStatus(account, itemId, "COMPLETED");

        JsonNode group = footprintByPlace(account, "宽窄巷子");
        assertThat(group.path("source").asText()).isEqualTo("itinerary");
        assertThat(group.path("companions").asInt()).isEqualTo(2);
        assertThat(group.path("province").asText()).isEqualTo("四川省");
        assertThat(group.path("district").isNull()).isTrue();
        assertThat(group.path("stayDays").isNull()).isTrue();
        assertThat(group.path("transportMode").isNull()).isTrue();
        assertThat(group.path("perCapitaCost").isNull()).isTrue();

        // 独自出行：partySize=1 → companions=0（0 是合法值，不能被当成「未填」跳过）
        Account solo = registerNew();
        long soloTrip = createTrip(solo, "苏州", LocalDate.now(), 1, 1);
        long soloItem = addItem(solo, soloTrip, "平江路");
        setStatus(solo, soloItem, "COMPLETED");
        JsonNode alone = footprintByPlace(solo, "平江路");
        assertThat(alone.path("companions").isNull()).isFalse();
        assertThat(alone.path("companions").asInt()).isZero();
        assertThat(alone.path("province").asText()).isEqualTo("江苏省");
    }

    @Test
    @DisplayName("用户补录的 province 优先：重新同步行程项不会把省份覆盖成白名单值")
    void itineraryResyncKeepsUserProvince() throws Exception {
        Account account = registerNew();
        long tripId = createTrip(account, "成都", LocalDate.now(), 2);
        long itemId = addItem(account, tripId, "宽窄巷子");
        setStatus(account, itemId, "COMPLETED");
        long footprintId = footprintByPlace(account, "宽窄巷子").path("id").asLong();

        mockMvc.perform(put("/api/footprints/" + footprintId)
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"province\":\"云南省\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.province").value("云南省"));

        // 重新同步（如再次打卡）：用户填的省份必须保留，不能被白名单的「四川省」覆盖
        mockMvc.perform(post("/api/footprints/from-itinerary/" + itemId)
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(footprintId))
                .andExpect(jsonPath("$.data.province").value("云南省"));
    }

    @Test
    @DisplayName("手工新增：未传 province 按城市补、显式值优先、未知城市保持 null；PUT 清空后不被补回")
    void manualCreateAutoFillsProvinceAndUpdateNeverDoes() throws Exception {
        Account account = registerNew();
        long beijing = createFull(account, """
                {"placeName":"故宫","cityName":"北京","visitedAt":"2026-05-01T09:00:00"}
                """).path("id").asLong();
        mockMvc.perform(get("/api/footprints/" + beijing).header("Authorization", account.bearer()))
                .andExpect(jsonPath("$.data.province").value("北京市"));

        // 显式合法值优先：城市可解析也照用户传的存
        createFull(account, """
                {"placeName":"西湖","cityName":"杭州","province":"浙江省","visitedAt":"2026-05-02"}
                """);
        mockMvc.perform(get("/api/footprints").param("province", "浙江省")
                        .header("Authorization", account.bearer()))
                .andExpect(jsonPath("$.pagination.total").value(1));

        // 未知城市补不出省份：保持 null（不是猜一个）
        JsonNode unknown = createFull(account, """
                {"placeName":"某个古镇","cityName":"古镇","visitedAt":"2026-05-03"}
                """);
        assertThat(unknown.path("province").isNull()).isTrue();

        // PUT 清空是用户显式动作：保持 null，不能又被白名单补回来
        mockMvc.perform(put("/api/footprints/" + beijing)
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"province\":\"\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.province").value(nullValue()));
        mockMvc.perform(get("/api/footprints/" + beijing).header("Authorization", account.bearer()))
                .andExpect(jsonPath("$.data.province").value(nullValue()));
    }

    @Test
    @DisplayName("存量兼容：只带 user_id/place_name/visited_at 的行可读，六个新字段为 null 且不被省份筛选命中")
    void legacyFootprintWithoutExtendedFieldsIsReadable() throws Exception {
        Account account = registerNew();
        // 直接落库模拟 V35 存量行（不经过接口，六个新字段没有任何取值）
        Footprint legacy = footprintRepository.save(Footprint.builder()
                .userId(account.id())
                .placeName("老地方")
                .visitedAt(LocalDateTime.of(2024, 5, 1, 9, 0))
                .source(Footprint.SOURCE_MANUAL)
                .build());

        mockMvc.perform(get("/api/footprints/" + legacy.getId()).header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.placeName").value("老地方"))
                .andExpect(jsonPath("$.data.province").value(nullValue()))
                .andExpect(jsonPath("$.data.district").value(nullValue()))
                .andExpect(jsonPath("$.data.stayDays").value(nullValue()))
                .andExpect(jsonPath("$.data.companions").value(nullValue()))
                .andExpect(jsonPath("$.data.transportMode").value(nullValue()))
                .andExpect(jsonPath("$.data.perCapitaCost").value(nullValue()));

        mockMvc.perform(get("/api/footprints").param("province", "浙江省")
                        .header("Authorization", account.bearer()))
                .andExpect(jsonPath("$.pagination.total").value(0));
        mockMvc.perform(get("/api/footprints").header("Authorization", account.bearer()))
                .andExpect(jsonPath("$.pagination.total").value(1));
    }

    @Test
    @DisplayName("/api/footprints/years：按年计数年份倒序、空用户 []、别的用户不串号、未登录 401")
    void footprintYearsAggregation() throws Exception {
        Account account = registerNew();
        createFull(account, "{\"placeName\":\"甲\",\"visitedAt\":\"2023-05-01\"}");
        createFull(account, "{\"placeName\":\"乙\",\"visitedAt\":\"2025-03-02\"}");
        createFull(account, "{\"placeName\":\"丙\",\"visitedAt\":\"2025-10-02\"}");
        createFull(account, "{\"placeName\":\"丁\",\"visitedAt\":\"2026-01-02\"}");

        // 只含有数据的年份，年份倒序；同一年的事件聚合在一条里
        mockMvc.perform(get("/api/footprints/years").header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(3))
                .andExpect(jsonPath("$.data[0].year").value(2026))
                .andExpect(jsonPath("$.data[0].count").value(1))
                .andExpect(jsonPath("$.data[1].year").value(2025))
                .andExpect(jsonPath("$.data[1].count").value(2))
                .andExpect(jsonPath("$.data[2].year").value(2023))
                .andExpect(jsonPath("$.data[2].count").value(1));

        // 另一个用户的数据不串号
        Account other = registerNew();
        createFull(other, "{\"placeName\":\"戊\",\"visitedAt\":\"2024-07-01\"}");
        mockMvc.perform(get("/api/footprints/years").header("Authorization", other.bearer()))
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].year").value(2024));
        mockMvc.perform(get("/api/footprints/years").header("Authorization", account.bearer()))
                .andExpect(jsonPath("$.data.length()").value(3));

        // 空用户 → []（不是 null，也不报错）
        Account empty = registerNew();
        mockMvc.perform(get("/api/footprints/years").header("Authorization", empty.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));

        mockMvc.perform(get("/api/footprints/years")).andExpect(status().isUnauthorized());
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
    @DisplayName("大 JPEG 上传：原图长边收到 2400、自动生成缩略图；variant=thumb 可读、非法 variant 400")
    void largePhotoIsCompressedAndThumbnailed() throws Exception {
        Account account = registerNew();
        long footprintId = createManual(account, null, "洱海", "大理", "2026-04-05T10:00:00")
                .path("id").asLong();

        mockMvc.perform(multipart("/api/footprints/" + footprintId + "/photos")
                        .file(jpegFile("洱海.jpg", jpegOf(3200, 1600)))
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.MULTIPART_FORM_DATA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.contentType").value("image/jpeg"))
                .andExpect(jsonPath("$.data.thumbUrl", containsString("variant=thumb")));

        FootprintPhoto photo = footprintPhotoRepository
                .findByFootprintIdOrderBySortOrderAscIdAsc(footprintId).get(0);
        BufferedImage stored = readStored(photo.getStoredName());
        assertThat(Math.max(stored.getWidth(), stored.getHeight())).isEqualTo(2400);
        assertThat(photoStore.exists(PhotoImages.thumbnailName(photo.getStoredName()))).isTrue();

        MvcResult thumb = mockMvc.perform(get("/api/footprint-photos/" + photo.getId() + "/raw")
                        .param("variant", "thumb")
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "image/jpeg"))
                .andReturn();
        BufferedImage thumbnail = ImageIO.read(
                new ByteArrayInputStream(thumb.getResponse().getContentAsByteArray()));
        assertThat(thumbnail.getWidth()).isEqualTo(480);
        assertThat(thumbnail.getHeight()).isEqualTo(240);

        mockMvc.perform(get("/api/footprint-photos/" + photo.getId() + "/raw")
                        .param("variant", "large")
                        .header("Authorization", account.bearer()))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("EXIF 方向：竖拍照片的缩略图按显示方向生成（宽高交换），原图像素不动")
    void thumbnailRespectsExifOrientation() throws Exception {
        Account account = registerNew();
        long footprintId = createManual(account, null, "布达拉宫", "拉萨", "2026-06-01T09:00:00")
                .path("id").asLong();
        // 手机竖拍：像素是横的（1200x600），EXIF Orientation=6 告诉查看器顺时针转 90°
        long photoId = uploadPhoto(account, footprintId,
                jpegFile("竖拍.jpg", withExifOrientation(jpegOf(1200, 600), 6)));

        FootprintPhoto photo = footprintPhotoRepository.findById(photoId).orElseThrow();
        BufferedImage stored = readStored(photo.getStoredName());
        assertThat(stored.getWidth()).isEqualTo(1200);
        assertThat(stored.getHeight()).isEqualTo(600);

        MvcResult thumb = mockMvc.perform(get("/api/footprint-photos/" + photoId + "/raw")
                        .param("variant", "thumb")
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andReturn();
        BufferedImage thumbnail = ImageIO.read(
                new ByteArrayInputStream(thumb.getResponse().getContentAsByteArray()));
        assertThat(thumbnail.getWidth()).isEqualTo(240);
        assertThat(thumbnail.getHeight()).isEqualTo(480);
    }

    @Test
    @DisplayName("存量照片没有缩略图：首次读取 variant=thumb 时懒生成并回写")
    void thumbnailIsGeneratedLazilyForExistingPhoto() throws Exception {
        Account account = registerNew();
        long footprintId = createManual(account, null, "鼓浪屿", "厦门", "2025-10-02T09:00:00")
                .path("id").asLong();
        byte[] jpeg = jpegOf(1000, 500);
        String storedName = "legacy-" + UUID.randomUUID().toString().replace("-", "") + ".jpg";
        photoStore.store(jpeg, storedName, "image/jpeg");
        FootprintPhoto legacy = footprintPhotoRepository.save(FootprintPhoto.builder()
                .footprintId(footprintId)
                .userId(account.id())
                .storedName(storedName)
                .originalName("旧照片.jpg")
                .contentType("image/jpeg")
                .sizeBytes((long) jpeg.length)
                .sortOrder(0)
                .build());
        String thumbName = PhotoImages.thumbnailName(storedName);
        assertThat(photoStore.exists(thumbName)).isFalse();

        MvcResult result = mockMvc.perform(get("/api/footprint-photos/" + legacy.getId() + "/raw")
                        .param("variant", "thumb")
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(photoStore.exists(thumbName)).isTrue();
        BufferedImage thumbnail = ImageIO.read(
                new ByteArrayInputStream(result.getResponse().getContentAsByteArray()));
        assertThat(thumbnail.getWidth()).isEqualTo(480);
        assertThat(thumbnail.getHeight()).isEqualTo(240);
    }

    @Test
    @DisplayName("删除照片同时清理原图与缩略图两份对象")
    void deletingPhotoRemovesOriginalAndThumbnail() throws Exception {
        Account account = registerNew();
        long footprintId = createManual(account, null, "洪崖洞", "重庆", "2026-02-14T20:00:00")
                .path("id").asLong();
        long photoId = uploadPhoto(account, footprintId, jpegFile("夜景.jpg", jpegOf(800, 600)));

        FootprintPhoto photo = footprintPhotoRepository.findById(photoId).orElseThrow();
        String storedName = photo.getStoredName();
        String thumbName = PhotoImages.thumbnailName(storedName);
        assertThat(photoStore.exists(thumbName)).isTrue();

        mockMvc.perform(delete("/api/footprint-photos/" + photoId)
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk());
        assertThat(photoStore.exists(storedName)).isFalse();
        assertThat(photoStore.exists(thumbName)).isFalse();
    }

    @Test
    @DisplayName("单条足迹最多 9 张照片：第 10 张被 400 拒绝，不落库")
    void footprintPhotoLimitIsNine() throws Exception {
        Account account = registerNew();
        long footprintId = createManual(account, null, "外滩", "上海", "2026-01-01T10:00:00")
                .path("id").asLong();
        for (int i = 0; i < 9; i++) {
            uploadPhoto(account, footprintId, pngFile());
        }

        mockMvc.perform(multipart("/api/footprints/" + footprintId + "/photos")
                        .file(pngFile())
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.MULTIPART_FORM_DATA))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("9")));
        mockMvc.perform(get("/api/footprints/" + footprintId + "/photos")
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(9));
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

    // ==================== V39 标签 ====================

    @Test
    @DisplayName("标签：同名词复用、忽略大小写、联想按使用频次排序且最多 10 条")
    void tagsAreReusedAndSuggestionsRanked() throws Exception {
        Account account = registerNew();
        JsonNode first = createFull(account, """
                {"placeName":"外滩","cityName":"上海","visitedAt":"2026-05-02T10:30:00",
                 "province":"上海市","tags":["蜜月","海边","蜜月"]}
                """);
        // 去重后按名称升序
        assertThat(first.path("tags").size()).isEqualTo(2);
        assertThat(first.path("tags").get(0).asText()).isEqualTo("海边");
        assertThat(first.path("tags").get(1).asText()).isEqualTo("蜜月");

        createFull(account, """
                {"placeName":"鼓浪屿","cityName":"厦门","visitedAt":"2025-08-09T09:30:00",
                 "tags":["蜜月","Beach"]}
                """);
        createFull(account, """
                {"placeName":"平江路","cityName":"苏州","visitedAt":"2024-05-03T16:45:00",
                 "tags":["beach"]}
                """);

        MvcResult tagsResult = mockMvc.perform(get("/api/tags").header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode tags = body(tagsResult).path("data");
        // 三个名字：蜜月(2)、Beach(2，与 beach 复用同一行)、海边(1)；同频按名称升序
        assertThat(tags.size()).isEqualTo(3);
        assertThat(tags.get(0).path("name").asText()).isEqualTo("Beach");
        assertThat(tags.get(0).path("usageCount").asLong()).isEqualTo(2);
        assertThat(tags.get(1).path("name").asText()).isEqualTo("蜜月");
        assertThat(tags.get(1).path("usageCount").asLong()).isEqualTo(2);
        assertThat(tags.get(2).path("name").asText()).isEqualTo("海边");

        // 联想关键词过滤
        mockMvc.perform(get("/api/tags?keyword=海").header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].name").value("海边"));

        // 标签筛选忽略大小写，并与年份组合在同一层 AND
        mockMvc.perform(get("/api/footprints?tag=beach").header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pagination.total").value(2));
        mockMvc.perform(get("/api/footprints?tag=蜜月&year=2025").header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pagination.total").value(1))
                .andExpect(jsonPath("$.data[0].placeName").value("鼓浪屿"));
    }

    @Test
    @DisplayName("标签：修改传空数组清空、非本人标签 404、删标签只解绑不删足迹")
    void tagReplacementDeletionAndIsolation() throws Exception {
        Account owner = registerNew();
        Account other = registerNew();
        JsonNode created = createFull(owner, """
                {"placeName":"外滩","cityName":"上海","visitedAt":"2026-05-02T10:30:00","tags":["蜜月","亲子"]}
                """);
        long footprintId = created.path("id").asLong();
        createFull(owner, """
                {"placeName":"平江路","cityName":"苏州","visitedAt":"2026-05-03T09:00:00","tags":["蜜月"]}
                """);

        // 别的用户看不到、也删不了别人的标签
        mockMvc.perform(get("/api/tags").header("Authorization", other.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
        mockMvc.perform(get("/api/footprints?tag=蜜月").header("Authorization", other.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pagination.total").value(0));

        long tagId = body(mockMvc.perform(get("/api/tags?keyword=亲子").header("Authorization", owner.bearer()))
                .andExpect(status().isOk())
                .andReturn()).path("data").get(0).path("id").asLong();
        mockMvc.perform(delete("/api/tags/" + tagId).header("Authorization", other.bearer()))
                .andExpect(status().isNotFound());

        // 修改传空数组 = 清空该足迹的标签；足迹本身与其它标签不受影响
        mockMvc.perform(put("/api/footprints/" + footprintId)
                        .header("Authorization", owner.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tags\":[]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.tags.length()").value(0));
        // 清空的是该足迹的全部标签：另一条足迹的「蜜月」还在
        mockMvc.perform(get("/api/footprints?tag=亲子").header("Authorization", owner.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pagination.total").value(0));
        mockMvc.perform(get("/api/footprints?tag=蜜月").header("Authorization", owner.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pagination.total").value(1));

        // 删标签：绑定行清掉，足迹保留（DoD：删标签不删足迹）
        mockMvc.perform(delete("/api/tags/" + tagId).header("Authorization", owner.bearer()))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/footprints?tag=亲子").header("Authorization", owner.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pagination.total").value(0));
        mockMvc.perform(get("/api/footprints").header("Authorization", owner.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pagination.total").value(2));
        mockMvc.perform(delete("/api/tags/" + tagId).header("Authorization", owner.bearer()))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("标签：单条最多 10 个、单名最多 20 字，超限 400 且不落库")
    void tagLimitsAreEnforced() throws Exception {
        Account account = registerNew();
        String eleven = "[\"t1\",\"t2\",\"t3\",\"t4\",\"t5\",\"t6\",\"t7\",\"t8\",\"t9\",\"t10\",\"t11\"]";
        mockMvc.perform(post("/api/footprints")
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"placeName\":\"外滩\",\"tags\":" + eleven + "}"))
                .andExpect(status().isBadRequest());
        String tooLong = "a".repeat(21);
        mockMvc.perform(post("/api/footprints")
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"placeName\":\"外滩\",\"tags\":[\"" + tooLong + "\"]}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/footprints").header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pagination.total").value(0));
    }

    @Test
    @DisplayName("列表封面：有照片时带 coverThumbUrl（第一张的 thumb），没有照片时为 null")
    void listCarriesCoverThumbUrl() throws Exception {
        Account account = registerNew();
        long footprintId = createManual(account, null, "外滩", "上海", "2026-05-02T10:30:00")
                .path("id").asLong();

        mockMvc.perform(get("/api/footprints").header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].coverThumbUrl").value(nullValue()));

        long firstPhotoId = uploadPhoto(account, footprintId, jpegFile("外滩.jpg", jpegOf(80, 60)));
        MvcResult listed = mockMvc.perform(get("/api/footprints").header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode item = body(listed).path("data").get(0);
        assertThat(item.path("coverThumbUrl").asText())
                .isEqualTo("/api/footprint-photos/" + firstPhotoId + "/raw?variant=thumb");
        mockMvc.perform(get(item.path("coverThumbUrl").asText()).header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", startsWith("image/jpeg")));

        // 追加第二张不改变封面：封面取 sort_order 最小的第一张
        uploadPhoto(account, footprintId, jpegFile("夜景.jpg", jpegOf(80, 60)));
        MvcResult listedAgain = mockMvc.perform(get("/api/footprints").header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(body(listedAgain).path("data").get(0).path("coverThumbUrl").asText())
                .isEqualTo("/api/footprint-photos/" + firstPhotoId + "/raw?variant=thumb");
    }
}