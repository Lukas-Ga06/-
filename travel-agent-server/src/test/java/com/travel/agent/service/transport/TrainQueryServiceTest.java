package com.travel.agent.service.transport;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.agent.exception.BusinessException;
import com.travel.agent.tool.AgentTool;
import com.travel.agent.tool.RiskLevel;
import com.travel.agent.tool.ToolRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 12306 车次查询的契约测试：fixture 全部来自真实探针（{@code src/test/resources/mcp/train12306/}），
 * 不触网（R6）。
 *
 * <p>重点钉住三条容易踩的坑：
 * <ol>
 *   <li>{@code format=json} 返回的是 JSON <b>数组文本</b>，不是对象；</li>
 *   <li>城市识别失败时 tools/call 仍然成功，错误以 {@code "Error: ..."} 文本返回；</li>
 *   <li>治理闸门拒绝要快速降级为 UNAVAILABLE，且<b>只调用一次</b>（不重试、不排队）。</li>
 * </ol>
 */
class TrainQueryServiceTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    @DisplayName("解析真实 get-tickets JSON：车次/到发站/时长/二等座票价与余票")
    void parsesRealGetTicketsPayload() throws Exception {
        StubTool tool = new StubTool("mcp_train12306_get_tickets", fixture("get-tickets.json"));
        TrainQueryService service = service(tool);

        TrainQueryResult result = service.query("太原", "北京", LocalDate.of(2026, 12, 10), 5);

        assertEquals(TrainQueryResult.Status.AVAILABLE, result.status());
        assertNotNull(result.queriedAt());
        assertEquals(5, result.options().size(), "fixture 是 limitedNum=5 的真实响应");

        TrainOption first = result.options().get(0);
        assertEquals("G2512", first.trainCode());
        assertEquals("太原南", first.departureStation());
        assertEquals("清河", first.arrivalStation());
        assertEquals("06:38", first.departureTime());
        assertEquals("10:25", first.arrivalTime());
        assertEquals("03:47", first.duration());
        assertEquals(227, first.durationMinutes());
        assertEquals(280, first.secondClassPriceYuan());
        assertEquals("有", first.secondClassRemaining());
        assertEquals(4, first.seats().size(), "商务/一等/二等/无座");

        // 同一趟车到达同城不同站是两条真实记录，不能按车次去重
        long sameTrain = result.options().stream().filter(option -> "G2512".equals(option.trainCode())).count();
        assertEquals(2, sameTrain, "G2512 到北京北与清河是两条不同的到达方案");

        Map<String, Object> args = tool.lastArgs.get();
        assertEquals("2026-12-10", args.get("date"));
        assertEquals("太原", args.get("fromStation"));
        assertEquals("北京", args.get("toStation"));
        assertEquals("json", args.get("format"), "必须显式要 JSON，否则拿到的是文本表格");
        assertEquals(5, args.get("limitedNum"));
    }

    @Test
    @DisplayName("空数组是 NO_RESULTS，不是失败")
    void emptyArrayIsNoResults() {
        TrainQueryResult result = service(new StubTool("mcp_train12306_get_tickets", "[]"))
                .query("太原", "北京", LocalDate.of(2026, 12, 10), 5);

        assertEquals(TrainQueryResult.Status.NO_RESULTS, result.status());
        assertTrue(result.options().isEmpty());
        assertNotNull(result.hint());
    }

    @Test
    @DisplayName("服务端把「站名不存在」放进成功调用的文本里：识别为 INVALID_REQUEST")
    void stationNotFoundTextIsInvalidRequest() {
        StubTool tool = new StubTool("mcp_train12306_get_tickets",
                "Error: Station not found. FromStationResult: null, ToStationResult: BJP.");
        TrainQueryResult result = service(tool).query("不存在的城市", "北京", LocalDate.of(2026, 12, 10), 5);

        assertEquals(TrainQueryResult.Status.INVALID_REQUEST, result.status());
        assertTrue(result.hint().contains("Station not found"), result.hint());
        assertEquals(1, tool.calls.get());
    }

    @Test
    @DisplayName("未接入 12306 工具：UNAVAILABLE，且提示指向配置")
    void missingToolIsUnavailable() {
        TrainQueryResult result = service(new StubTool("mcp_amap_maps_geo", "[]"))
                .query("太原", "北京", LocalDate.of(2026, 12, 10), 5);

        assertEquals(TrainQueryResult.Status.UNAVAILABLE, result.status());
        assertTrue(result.hint().contains("未接入"), result.hint());
    }

    @Test
    @DisplayName("治理闸门拒绝：UNAVAILABLE 且只调用一次（不重试、不排队）")
    void governorRejectionFailsFastWithoutRetry() {
        StubTool tool = new StubTool("mcp_train12306_get_tickets", "",
                new BusinessException(503, "每分钟调用上限已用尽（server=train12306，上限 30 次/分钟）"));
        TrainQueryResult result = service(tool).query("太原", "北京", LocalDate.of(2026, 12, 10), 5);

        assertEquals(TrainQueryResult.Status.UNAVAILABLE, result.status());
        assertEquals(1, tool.calls.get(), "被限流/熔断后不允许自动重试");
        assertTrue(result.hint().contains("每分钟调用上限"), result.hint());
    }

    @Test
    @DisplayName("非 JSON 文本：UNKNOWN，不抛异常打断主流程")
    void malformedPayloadIsUnknown() {
        TrainQueryResult result = service(new StubTool("mcp_train12306_get_tickets", "车次  G123  太原南 ..."))
                .query("太原", "北京", LocalDate.of(2026, 12, 10), 5);

        assertEquals(TrainQueryResult.Status.UNKNOWN, result.status());
        assertTrue(result.options().isEmpty());
    }

    @Test
    @DisplayName("入参不全：INVALID_REQUEST，且不发起工具调用")
    void blankInputIsRejectedBeforeCallingTool() {
        StubTool tool = new StubTool("mcp_train12306_get_tickets", "[]");
        TrainQueryService service = service(tool);

        assertEquals(TrainQueryResult.Status.INVALID_REQUEST, service.query("", "北京", LocalDate.now(), 5).status());
        assertEquals(TrainQueryResult.Status.INVALID_REQUEST, service.query("太原", "北京", null, 5).status());
        assertEquals(0, tool.calls.get(), "参数不全时不应消耗上游配额");
    }

    @Test
    @DisplayName("录制的 tools/list 契约：我们依赖的工具名与必填参数仍在")
    void recordedToolsListStillMatchesAssumptions() throws Exception {
        JsonNode tools = MAPPER.readTree(fixture("tools-list.json"));

        JsonNode tickets = findTool(tools, "get-tickets");
        assertNotNull(tickets, "get-tickets 是车次查询的唯一入口");
        List<String> required = MAPPER.convertValue(tickets.path("inputSchema").path("required"), List.class);
        assertTrue(required.containsAll(List.of("date", "fromStation", "toStation")), required.toString());

        JsonNode format = tickets.path("inputSchema").path("properties").path("format");
        assertFalse(format.isMissingNode(), "缺少 format 参数就无法要求 JSON 返回");
        assertTrue(format.path("description").asText("").contains("json"), "format 必须支持 json");
        assertNull(findTool(tools, "no-such-tool"), "查找器本身要能区分存在与不存在");
    }

    private static JsonNode findTool(JsonNode tools, String name) {
        for (JsonNode tool : tools) {
            if (name.equals(tool.path("name").asText())) {
                return tool;
            }
        }
        return null;
    }

    private static TrainQueryService service(AgentTool tool) {
        return new TrainQueryService(new ToolRegistry(List.of(tool)), MAPPER);
    }

    private static String fixture(String name) throws IOException {
        try (InputStream in = TrainQueryServiceTest.class.getResourceAsStream("/mcp/train12306/" + name)) {
            assertNotNull(in, "缺少 fixture: " + name);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static final class StubTool implements AgentTool {

        private final String name;
        private final String response;
        private final RuntimeException failure;
        private final AtomicInteger calls = new AtomicInteger();
        private final AtomicReference<Map<String, Object>> lastArgs = new AtomicReference<>();

        StubTool(String name, String response) {
            this(name, response, null);
        }

        StubTool(String name, String response, RuntimeException failure) {
            this.name = name;
            this.response = response;
            this.failure = failure;
        }

        @Override
        public String getName() {
            return name;
        }

        @Override
        public String getDescription() {
            return "test stub";
        }

        @Override
        public RiskLevel getRiskLevel() {
            return RiskLevel.LOW;
        }

        @Override
        public Object execute(Map<String, Object> args) {
            calls.incrementAndGet();
            lastArgs.set(args);
            if (failure != null) {
                throw failure;
            }
            return response;
        }
    }
}