package com.travel.agent.service.transport;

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
 * 航班查询的契约测试：fixture 全部按真实结构合成（不复制真实样本，服务条款禁止公开发布其数据），不触网（R6）。
 *
 * <p>重点钉住四条真实探针（2026-12-03）发现的坑：
 * <ol>
 *   <li>返回文本是 Python dict repr（单引号），不是 JSON；</li>
 *   <li>「无结果」是成功调用 + data.error_code=10，不是 isError——误判成故障会白触发熔断；</li>
 *   <li>参数错误与 401/403 都是 isError 文本，被包成 502，必须按文本区分可行动原因；</li>
 *   <li>城市不在映射表时不发起一次必然失败的计费调用。</li>
 * </ol>
 */
class FlightQueryServiceTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final LocalDate DATE = LocalDate.of(2026, 12, 10);
    private static final String TOOL_NAME = "mcp_variflight_searchflightsbydeparr";

    @Test
    @DisplayName("解析合成 fixture：航班号/机场/时刻/状态/准点率/时长，并带上查询参数")
    void parsesSyntheticPayload() throws Exception {
        StubTool tool = new StubTool(TOOL_NAME, fixture("search-flights.txt"));
        FlightQueryService service = service(tool);

        FlightQueryResult result = service.query("上海", "北京", DATE, 5);

        assertEquals(FlightQueryResult.Status.AVAILABLE, result.status());
        assertNotNull(result.queriedAt());
        assertEquals(2, result.options().size());

        FlightOption first = result.options().get(0);
        assertEquals("EX1001", first.flightNo());
        assertEquals("示例航空", first.airline());
        assertEquals("A320", first.aircraftType());
        assertEquals("示例出发机场", first.depAirport());
        assertEquals("示例到达机场", first.arrAirport());
        assertEquals("07:25", first.departTime());
        assertEquals("09:50", first.arriveTime());
        assertEquals("计划", first.flightState());
        assertEquals("100.00%", first.ontimeRate());
        assertEquals(145, first.durationMinutes());

        Map<String, Object> args = tool.lastArgs.get();
        assertEquals("2026-12-10", args.get("date"));
        assertEquals("SHA", args.get("depcity"), "中文城市名要映射成 IATA 城市码");
        assertEquals("BJS", args.get("arrcity"));
        assertEquals(5, args.get("limit"));
        assertEquals("summary", args.get("detail"), "只要摘要字段，别把值机柜台等细节灌进提示词");
    }

    @Test
    @DisplayName("无结果：成功调用 + error_code=10 → NO_RESULTS，不是失败")
    void noDataCodeIsNoResults() throws Exception {
        FlightQueryResult result = service(new StubTool(TOOL_NAME, fixture("no-flights.txt")))
                .query("上海", "北京", DATE, 5);

        assertEquals(FlightQueryResult.Status.NO_RESULTS, result.status());
        assertTrue(result.options().isEmpty());
        assertEquals("暂无数据", result.hint());
    }

    @Test
    @DisplayName("参数校验失败（isError 文本）：映射为 INVALID_REQUEST，且只调用一次")
    void validationErrorIsInvalidRequest() {
        StubTool tool = new StubTool(TOOL_NAME, "",
                new BusinessException(502, "外部工具 mcp_variflight_searchflightsbydeparr 暂时不可用："
                        + "Error executing tool searchFlightsByDepArr: 1 validation error for searchFlightsByDepArrArguments\n"
                        + "date\n  Field required"));
        FlightQueryResult result = service(tool).query("上海", "北京", DATE, 5);

        assertEquals(FlightQueryResult.Status.INVALID_REQUEST, result.status());
        assertTrue(result.hint().contains("参数不合法"), result.hint());
        assertEquals(1, tool.calls.get(), "参数错误不允许自动重试");
    }

    @Test
    @DisplayName("Key 无效（401 文本）：UNAVAILABLE，并明确指向 VARIFLIGHT_API_KEY")
    void invalidKeyIsUnavailableWithActionableHint() {
        StubTool tool = new StubTool(TOOL_NAME, "",
                new BusinessException(502, "外部工具 mcp_variflight_searchflightsbydeparr 暂时不可用："
                        + "Error executing tool searchFlightsByDepArr: [HTTP 401] Invalid API key. Check the X-API-Key header"));
        FlightQueryResult result = service(tool).query("上海", "北京", DATE, 5);

        assertEquals(FlightQueryResult.Status.UNAVAILABLE, result.status());
        assertTrue(result.hint().contains("Key 无效"), result.hint());
        assertTrue(result.hint().contains("VARIFLIGHT_API_KEY"), result.hint());
    }

    @Test
    @DisplayName("余额不足（403 文本）：UNAVAILABLE，提示充值")
    void insufficientBalanceIsUnavailableWithTopUpHint() {
        StubTool tool = new StubTool(TOOL_NAME, "",
                new BusinessException(502, "外部工具 mcp_variflight_searchflightsbydeparr 暂时不可用："
                        + "Error executing tool searchFlightsByDepArr: [HTTP 403] insufficient balance"));
        FlightQueryResult result = service(tool).query("上海", "北京", DATE, 5);

        assertEquals(FlightQueryResult.Status.UNAVAILABLE, result.status());
        assertTrue(result.hint().contains("额度不足"), result.hint());
    }

    @Test
    @DisplayName("治理闸门拒绝（503）：UNAVAILABLE，原因原样带出")
    void governorRejectionIsUnavailable() {
        StubTool tool = new StubTool(TOOL_NAME, "",
                new BusinessException(503, "今日调用上限已用尽（server=variflight，上限 40 次/日，次日 0 点恢复）"));
        FlightQueryResult result = service(tool).query("上海", "北京", DATE, 5);

        assertEquals(FlightQueryResult.Status.UNAVAILABLE, result.status());
        assertTrue(result.hint().contains("今日调用上限"), result.hint());
    }

    @Test
    @DisplayName("未接入 variflight：UNAVAILABLE，提示指向配置")
    void missingToolIsUnavailable() {
        FlightQueryResult result = service(new StubTool("mcp_amap_maps_geo", ""))
                .query("上海", "北京", DATE, 5);

        assertEquals(FlightQueryResult.Status.UNAVAILABLE, result.status());
        assertTrue(result.hint().contains("未接入"), result.hint());
    }

    @Test
    @DisplayName("城市不在 IATA 映射表：INVALID_REQUEST，且不发起计费调用")
    void unknownCityIsRejectedBeforeCallingTool() {
        StubTool tool = new StubTool(TOOL_NAME, "");
        FlightQueryResult result = service(tool).query("某某小城", "北京", DATE, 5);

        assertEquals(FlightQueryResult.Status.INVALID_REQUEST, result.status());
        assertTrue(result.hint().contains("暂不支持该城市"), result.hint());
        assertEquals(0, tool.calls.get(), "不支持的参数不应消耗按次计费的配额");
    }

    @Test
    @DisplayName("入参不全：INVALID_REQUEST，且不调用工具")
    void blankInputIsRejectedBeforeCallingTool() {
        StubTool tool = new StubTool(TOOL_NAME, "");
        FlightQueryService service = service(tool);

        assertEquals(FlightQueryResult.Status.INVALID_REQUEST, service.query("", "北京", DATE, 5).status());
        assertEquals(FlightQueryResult.Status.INVALID_REQUEST, service.query("上海", "北京", null, 5).status());
        assertEquals(0, tool.calls.get());
    }

    @Test
    @DisplayName("业务码非 200 / 文本无法解析：UNKNOWN，不伪装成「没有航班」")
    void malformedPayloadsAreUnknown() {
        FlightQueryResult errorCode = service(new StubTool(TOOL_NAME,
                "Flight search results: {'code': 500, 'message': 'Server Error', 'data': []}"))
                .query("上海", "北京", DATE, 5);
        assertEquals(FlightQueryResult.Status.UNKNOWN, errorCode.status());

        FlightQueryResult broken = service(new StubTool(TOOL_NAME, "Flight search results: {not-a-literal"))
                .query("上海", "北京", DATE, 5);
        assertEquals(FlightQueryResult.Status.UNKNOWN, broken.status());
    }

    @Test
    @DisplayName("城市码：接受「市」后缀，未收录返回 null；时刻与时长解析容错")
    void cityCodesAndTimeParsing() {
        assertEquals("BJS", FlightQueryService.cityCode("北京市"));
        assertEquals("SHA", FlightQueryService.cityCode(" 上海 "));
        assertNull(FlightQueryService.cityCode("不存在的城市"));

        assertEquals("07:25", FlightQueryService.clock("2026-12-10 07:25:00"));
        assertEquals("", FlightQueryService.clock("07:25"));
        assertEquals(145, FlightQueryService.durationMinutes(
                "2026-12-10 07:25:00", "2026-12-10 09:50:00"));
        assertEquals(0, FlightQueryService.durationMinutes("bad", "worse"));
        assertFalse(FlightQueryService.durationMinutes("2026-12-10 09:50:00",
                "2026-12-10 07:25:00") > 0, "到达早于起飞不编造正时长");
    }

    private static FlightQueryService service(AgentTool tool) {
        return new FlightQueryService(new ToolRegistry(List.of(tool)), MAPPER);
    }

    private static String fixture(String name) throws IOException {
        try (InputStream in = FlightQueryServiceTest.class.getResourceAsStream("/mcp/variflight/" + name)) {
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
            return "stub";
        }

        @Override
        public RiskLevel getRiskLevel() {
            return RiskLevel.LOW;
        }

        @Override
        public boolean readOnly() {
            return true;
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