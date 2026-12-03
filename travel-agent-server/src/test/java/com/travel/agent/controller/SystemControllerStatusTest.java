package com.travel.agent.controller;

import com.travel.agent.config.AmapProperties;
import com.travel.agent.config.RateLimitProperties;
import com.travel.agent.llm.LlmModelProbe;
import com.travel.agent.llm.LlmProperties;
import com.travel.agent.llm.LlmRuntimeStatus;
import com.travel.agent.mcp.AmapMcpAdapter;
import com.travel.agent.mcp.McpToolBridge;
import com.travel.agent.service.AmapDataService;
import com.travel.agent.service.LlmQuotaService;
import com.travel.agent.service.PriceReferenceService;
import com.travel.agent.service.RouteService;
import com.travel.agent.service.WeatherService;
import com.travel.agent.tool.ToolRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * V2.2 验收 P2/P5 + P0-A：{@code /api/system/status} 的自报口径。
 *
 * <p>钉死：
 * <ul>
 *   <li>配了高德但最近一次真实调用失败（无效 Key）时，{@code routeProvider} 必须是 estimated，
 *       且 hint 不能宣称「使用高德真实路径」；</li>
 *   <li>{@code llmConfigured} 与 {@code llmVerified} 分离：配置了 Key 不代表最近一次调用成功；</li>
 *   <li>P0-A：MCP 接入状态（启用/连接/工具数/每 server 最近错误）与模型探测结果
 *       （可用/失败/尚未校验）如实暴露，且不泄露密钥。</li>
 * </ul>
 */
class SystemControllerStatusTest {

    private final LlmProperties llmProperties = mock(LlmProperties.class);
    private final RateLimitProperties rateLimitProperties = mock(RateLimitProperties.class);
    private final LlmQuotaService llmQuotaService = mock(LlmQuotaService.class);
    private final AmapProperties amapProperties = mock(AmapProperties.class);
    private final LlmRuntimeStatus llmRuntimeStatus = new LlmRuntimeStatus();
    private final McpToolBridge mcpToolBridge = mock(McpToolBridge.class);
    private final AmapMcpAdapter amapMcpAdapter = new AmapMcpAdapter();
    private final ToolRegistry toolRegistry = new ToolRegistry(List.of());
    private final LlmModelProbe llmModelProbe = mock(LlmModelProbe.class);
    private final WeatherService weatherService = mock(WeatherService.class);

    private SystemController controller(AmapDataService amap) {
        // 默认：真实天气尚未成功（没有一次成功调用就不许自报 open-meteo）
        when(weatherService.provider()).thenReturn("unavailable");
        return controller(new RouteService(amap), weatherService);
    }

    /** 路线/天气可直接换成 mock：只验证状态接口的时间戳映射与格式，不重复它们的真实调用链 */
    private SystemController controller(RouteService routeService, WeatherService weather) {
        when(llmProperties.getQuotaDailyLimit()).thenReturn(0);
        when(amapProperties.usable()).thenReturn(false);
        when(mcpToolBridge.status()).thenReturn(
                new McpToolBridge.McpStatusSnapshot(false, false, 0, List.of(), null));
        when(llmModelProbe.status()).thenReturn(new LlmModelProbe.ModelCheck(null, null, false));
        return new SystemController(llmProperties, rateLimitProperties,
                llmQuotaService, amapProperties, routeService, llmRuntimeStatus,
                new PriceReferenceService(), mcpToolBridge, amapMcpAdapter, toolRegistry, llmModelProbe,
                weather);
    }

    private static AmapDataService amap(boolean configured, boolean verified, String lastError) {
        AmapDataService amap = mock(AmapDataService.class);
        when(amap.routeAvailable()).thenReturn(configured);
        when(amap.routeVerified()).thenReturn(verified);
        when(amap.routeLastError()).thenReturn(lastError);
        return amap;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> data(SystemController controller) {
        return (Map<String, Object>) controller.status().getData();
    }

    @Test
    void configuredButUnverifiedAmapIsReportedAsEstimatedWithHonestHint() {
        Map<String, Object> data = data(controller(amap(true, false, null)));

        // routeProvider 取值域保持 amap|estimated，不新增枚举值（前端系统状态卡与既有测试依赖）
        assertThat(data.get("routeProvider")).isEqualTo(RouteService.SOURCE_ESTIMATED);
        assertThat(data.get("routeConfigured")).isEqualTo(true);
        assertThat(data.get("amapVerified")).isEqualTo(false);
        assertThat(data.get("routeLastError")).isNull();
        assertThat((String) data.get("routeHint")).contains("尚未验证").doesNotContain("使用高德真实路径规划");
    }

    @Test
    void failedRealCallIsNeverReportedAsAmapAndErrorCarriesInfocode() {
        Map<String, Object> data = data(controller(amap(true, false, "infocode=10001, info=INVALID_USER_KEY")));

        assertThat(data.get("routeProvider")).isEqualTo(RouteService.SOURCE_ESTIMATED);
        assertThat(data.get("routeConfigured")).isEqualTo(true);
        assertThat(data.get("amapVerified")).isEqualTo(false);
        assertThat((String) data.get("routeLastError")).contains("10001").contains("INVALID_USER_KEY");
        assertThat((String) data.get("routeHint")).contains("10001").doesNotContain("使用高德真实路径规划");
    }

    @Test
    void verifiedAmapReportsAmapAndRealPathHint() {
        Map<String, Object> data = data(controller(amap(true, true, null)));

        assertThat(data.get("routeProvider")).isEqualTo(RouteService.SOURCE_AMAP);
        assertThat(data.get("routeConfigured")).isEqualTo(true);
        assertThat(data.get("amapVerified")).isEqualTo(true);
        assertThat((String) data.get("routeHint")).contains("高德真实路径规划");
    }

    @Test
    void unconfiguredAmapReportsEstimatedWithConfigHint() {
        Map<String, Object> data = data(controller(amap(false, false, null)));

        assertThat(data.get("routeProvider")).isEqualTo(RouteService.SOURCE_ESTIMATED);
        assertThat(data.get("routeConfigured")).isEqualTo(false);
        assertThat(data.get("amapVerified")).isEqualTo(false);
        assertThat((String) data.get("routeHint")).contains("未配置");
    }

    @Test
    void llmVerifiedIsSeparatedFromConfigured() {
        when(llmProperties.usable()).thenReturn(true);
        when(llmProperties.getModel()).thenReturn("test-model");
        SystemController controller = controller(amap(false, false, null));

        // 配了 Key 但本次进程还没有一次成功调用：configured=true，verified=false
        assertThat(data(controller).get("llmConfigured")).isEqualTo(true);
        assertThat(data(controller).get("llmVerified")).isEqualTo(false);

        llmRuntimeStatus.recordSuccess();
        assertThat(data(controller).get("llmVerified")).isEqualTo(true);

        llmRuntimeStatus.recordFailure();
        assertThat(data(controller).get("llmVerified")).isEqualTo(false);
    }

    @Test
    @DisplayName("P0-A：MCP 启用且接入成功时如实报告连接、工具数与逐 server 状态")
    @SuppressWarnings("unchecked")
    void reportsMcpConnectedSnapshot() {
        SystemController controller = controller(amap(false, false, null));
        when(mcpToolBridge.status()).thenReturn(new McpToolBridge.McpStatusSnapshot(
                true, true, 3,
                List.of(new McpToolBridge.McpServerStatus("amap", true, 3, null)), null));

        Map<String, Object> data = data(controller);

        assertThat(data.get("mcpEnabled")).isEqualTo(true);
        assertThat(data.get("mcpConnected")).isEqualTo(true);
        assertThat(data.get("mcpToolCount")).isEqualTo(3);
        assertThat(data.get("mcpLastError")).isNull();
        assertThat((String) data.get("mcpHint")).contains("已接入 3 个外部工具");
        List<Map<String, Object>> servers = (List<Map<String, Object>>) data.get("mcpServers");
        assertThat(servers).singleElement().satisfies(server -> {
            assertThat(server.get("name")).isEqualTo("amap");
            assertThat(server.get("connected")).isEqualTo(true);
            assertThat(server.get("toolCount")).isEqualTo(3);
            assertThat(server.get("lastError")).isNull();
        });
        assertThat(data.get("amapMcpToolCount")).isEqualTo(0);
    }

    @Test
    @DisplayName("第二阶段：MCP 逐 server 治理计数出现在 status（calls/failures/rejected/circuit）")
    @SuppressWarnings("unchecked")
    void reportsMcpGovernanceCounters() {
        SystemController controller = controller(amap(false, false, null));
        when(mcpToolBridge.status()).thenReturn(new McpToolBridge.McpStatusSnapshot(
                true, true, 1,
                List.of(new McpToolBridge.McpServerStatus("amap", true, 1, null, 7, 2, 3, "half_open")), null));

        Map<String, Object> data = data(controller);

        List<Map<String, Object>> servers = (List<Map<String, Object>>) data.get("mcpServers");
        assertThat(servers).singleElement().satisfies(server -> {
            assertThat(server.get("calls")).isEqualTo(7);
            assertThat(server.get("failures")).isEqualTo(2);
            assertThat(server.get("rejected")).isEqualTo(3);
            assertThat(server.get("circuit")).isEqualTo("half_open");
            // 配额未配置：四项必须是 null，不能落成 0（0 会被读成「本窗口/本日没调用」）
            assertThat(server.get("callsThisMinute")).isNull();
            assertThat(server.get("maxCallsPerMinute")).isNull();
            assertThat(server.get("callsToday")).isNull();
            assertThat(server.get("maxCallsPerDay")).isNull();
        });
    }

    @Test
    @DisplayName("第三阶段：MCP 配额窗口出现在 status（分钟与日两道闸的已用/上限）")
    @SuppressWarnings("unchecked")
    void reportsMcpQuotaWindow() {
        SystemController controller = controller(amap(false, false, null));
        when(mcpToolBridge.status()).thenReturn(new McpToolBridge.McpStatusSnapshot(
                true, true, 1,
                List.of(new McpToolBridge.McpServerStatus("amap", true, 1, null, 40, 0, 0, "closed",
                        27, 30, 12, 40)),
                null));

        Map<String, Object> data = data(controller);

        List<Map<String, Object>> servers = (List<Map<String, Object>>) data.get("mcpServers");
        assertThat(servers).singleElement().satisfies(server -> {
            assertThat(server.get("callsThisMinute")).isEqualTo(27);
            assertThat(server.get("maxCallsPerMinute")).isEqualTo(30);
            assertThat(server.get("callsToday")).isEqualTo(12);
            assertThat(server.get("maxCallsPerDay")).isEqualTo(40);
        });
    }

    @Test
    @DisplayName("P0-A：MCP 接入失败时 mcpConnected=false，最近错误可见且 hint 不宣称可用")
    void reportsMcpFailure() {
        SystemController controller = controller(amap(false, false, null));
        when(mcpToolBridge.status()).thenReturn(new McpToolBridge.McpStatusSnapshot(
                true, true, 0,
                List.of(new McpToolBridge.McpServerStatus("amap", false, 0, "connect timed out")),
                "connect timed out"));

        Map<String, Object> data = data(controller);

        assertThat(data.get("mcpEnabled")).isEqualTo(true);
        assertThat(data.get("mcpConnected")).isEqualTo(false);
        assertThat(data.get("mcpToolCount")).isEqualTo(0);
        assertThat(data.get("mcpLastError")).isEqualTo("connect timed out");
        assertThat((String) data.get("mcpHint")).contains("接入失败").contains("connect timed out");
    }

    @Test
    @DisplayName("P0-A：模型探测结论（不可用原因）与 provider host 如实暴露，不泄露 Key")
    void reportsModelProbeResult() {
        when(llmProperties.usable()).thenReturn(true);
        when(llmProperties.getModel()).thenReturn("deepseek-flash");
        when(llmProperties.providerHost()).thenReturn("api.deepseek.com");
        SystemController controller = controller(amap(false, false, null));
        when(llmModelProbe.status()).thenReturn(new LlmModelProbe.ModelCheck(
                Boolean.FALSE, "配置的模型「deepseek-flash」不在模型清单中；可用模型：deepseek-v4-pro", false));

        Map<String, Object> data = data(controller);

        assertThat(data.get("llmProvider")).isEqualTo("api.deepseek.com");
        assertThat(data.get("llmModelAvailable")).isEqualTo(false);
        assertThat((String) data.get("llmModelError")).contains("不在模型清单中").contains("deepseek-v4-pro");
        assertThat(data.get("llmModelCheckPending")).isEqualTo(false);
        assertThat(data.toString()).doesNotContain("sk-").doesNotContain("apiKey").doesNotContain("api-key");
    }

    @Test
    @DisplayName("P0-A：探测进行中 llmModelCheckPending=true、llmModelAvailable=null（未校验不是可用）")
    void reportsPendingModelCheck() {
        when(llmProperties.usable()).thenReturn(true);
        when(llmProperties.providerHost()).thenReturn("api.deepseek.com");
        SystemController controller = controller(amap(false, false, null));
        when(llmModelProbe.status()).thenReturn(new LlmModelProbe.ModelCheck(null, null, true));

        Map<String, Object> data = data(controller);

        assertThat(data.get("llmModelAvailable")).isNull();
        assertThat(data.get("llmModelCheckPending")).isEqualTo(true);
    }

    @Test
    @DisplayName("天气自报：真实预报成功才宣称 Open-Meteo；模拟只在开关下出现且明示")
    void reportsWeatherProviderHonestly() {
        // 先建 controller：controller() 会重置默认桩，桩必须在其后设置
        SystemController controller = controller(amap(false, false, null));

        // 最近一次真实调用成功 → 可以宣称真实天气
        when(weatherService.provider()).thenReturn("open-meteo");
        when(weatherService.lastError()).thenReturn(null);
        Map<String, Object> real = data(controller);
        assertThat(real.get("weatherProvider")).isEqualTo("open-meteo");
        assertThat(real.get("weatherLastError")).isNull();
        assertThat((String) real.get("weatherHint")).isEqualTo("真实天气：Open-Meteo（免费）");

        // 模拟开关（仅测试/离线演示）：必须明示，不能伪装成真实预报
        when(weatherService.provider()).thenReturn("simulated");
        Map<String, Object> simulated = data(controller);
        assertThat(simulated.get("weatherProvider")).isEqualTo("simulated");
        assertThat((String) simulated.get("weatherHint")).contains("模拟天气");

        // 拿不到真实天气：hint 必须带原因，不宣称真实天气
        when(weatherService.provider()).thenReturn("unavailable");
        when(weatherService.lastError()).thenReturn("网络不可达");
        Map<String, Object> down = data(controller);
        assertThat(down.get("weatherProvider")).isEqualTo("unavailable");
        assertThat(down.get("weatherLastError")).isEqualTo("网络不可达");
        assertThat((String) down.get("weatherHint"))
                .isEqualTo("未获取到真实天气：网络不可达");
    }

    @Test
    @DisplayName("P0-A：LLM 未配置时模型可用性保持 null（未校验），不产生伪结论")
    void modelAvailabilityStaysNullWhenLlmNotConfigured() {
        when(llmProperties.usable()).thenReturn(false);

        Map<String, Object> data = data(controller(amap(false, false, null)));

        assertThat(data.get("llmProvider")).isNull();
        assertThat(data.get("llmModelAvailable")).isNull();
        assertThat(data.get("llmModelCheckPending")).isEqualTo(false);
    }

    // ==================== 时间戳（P0 运维可见性，只做加法） ====================

    @Test
    @DisplayName("时间戳：从未真实验证过的组件返回 null，不拿 0 / 当前时间伪装")
    void neverVerifiedComponentsReportNullTimestamps() {
        Map<String, Object> data = data(controller(amap(false, false, null)));

        assertThat(data.get("llmLastVerifiedAt")).isNull();
        assertThat(data.get("llmLastFailureAt")).isNull();
        assertThat(data.get("amapLastVerifiedAt")).isNull();
        assertThat(data.get("amapLastFailureAt")).isNull();
        assertThat(data.get("weatherLastVerifiedAt")).isNull();
        assertThat(data.get("weatherLastFailureAt")).isNull();
    }

    @Test
    @DisplayName("LLM 时间戳：成功/失败各自记录，且既有 llmVerified 口径不变")
    void llmTimestampsFollowRealCalls() {
        SystemController controller = controller(amap(false, false, null));

        llmRuntimeStatus.recordSuccess();
        Map<String, Object> afterSuccess = data(controller);
        assertThat(afterSuccess.get("llmVerified")).isEqualTo(true);
        String verifiedAt = (String) afterSuccess.get("llmLastVerifiedAt");
        assertThat(verifiedAt).isNotNull();
        assertThat(afterSuccess.get("llmLastFailureAt")).isNull();
        // 带时区偏移的 ISO-8601（不是裸 epoch 毫秒）；解析回来应与本机偏移一致
        assertThat(verifiedAt).matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(Z|[+-]\\d{2}:\\d{2})");
        assertThat(OffsetDateTime.parse(verifiedAt).getOffset()).isEqualTo(OffsetDateTime.now().getOffset());

        llmRuntimeStatus.recordFailure();
        Map<String, Object> afterFailure = data(controller);
        assertThat(afterFailure.get("llmVerified")).isEqualTo(false);
        assertThat(afterFailure.get("llmLastFailureAt")).isNotNull();
        // 失败不清掉上一次成功时间：状态页要同时回答「最近成功」与「最近失败」
        assertThat(afterFailure.get("llmLastVerifiedAt")).isEqualTo(verifiedAt);
    }

    @Test
    @DisplayName("路线/天气时间戳：按带偏移的 ISO-8601 输出，与内部 OffsetDateTime 一致")
    void routeAndWeatherTimestampsAreIsoWithOffset() {
        OffsetDateTime routeSuccess = OffsetDateTime.of(2026, 11, 27, 21, 55, 2, 123_000_000,
                ZoneOffset.ofHours(8));
        OffsetDateTime routeFailure = routeSuccess.plusMinutes(5);
        OffsetDateTime weatherSuccess = routeSuccess.plusHours(1);
        OffsetDateTime weatherFailure = routeSuccess.plusHours(2);

        RouteService route = mock(RouteService.class);
        when(route.provider()).thenReturn("estimated");
        when(route.configured()).thenReturn(true);
        when(route.verified()).thenReturn(false);
        when(route.lastError()).thenReturn("infocode=10001, info=INVALID_USER_KEY");
        when(route.lastSuccessAt()).thenReturn(routeSuccess);
        when(route.lastFailureAt()).thenReturn(routeFailure);
        WeatherService weather = mock(WeatherService.class);
        when(weather.provider()).thenReturn("unavailable");
        when(weather.lastError()).thenReturn("网络不可达");
        when(weather.lastSuccessAt()).thenReturn(weatherSuccess);
        when(weather.lastFailureAt()).thenReturn(weatherFailure);

        Map<String, Object> data = data(controller(route, weather));

        assertThat(data.get("amapLastVerifiedAt")).isEqualTo("2026-11-27T21:55:02+08:00");
        assertThat(data.get("amapLastFailureAt")).isEqualTo("2026-11-27T22:00:02+08:00");
        assertThat(data.get("weatherLastVerifiedAt")).isEqualTo("2026-11-27T22:55:02+08:00");
        assertThat(data.get("weatherLastFailureAt")).isEqualTo("2026-11-27T23:55:02+08:00");
        // 截到秒：解析回来等于去掉纳秒的原值（毫秒/纳秒进状态页只会变噪）
        assertThat(OffsetDateTime.parse((String) data.get("amapLastVerifiedAt")))
                .isEqualTo(routeSuccess.truncatedTo(ChronoUnit.SECONDS));
        // 既有口径一个都没变
        assertThat(data.get("routeProvider")).isEqualTo(RouteService.SOURCE_ESTIMATED);
        assertThat(data.get("amapVerified")).isEqualTo(false);
        assertThat((String) data.get("routeLastError")).contains("10001");
        assertThat(data.get("weatherProvider")).isEqualTo("unavailable");
    }

    @Test
    @DisplayName("时间戳：整分钟也保留秒（toString 会省略 :ss），毫秒仍被截掉")
    void wholeMinuteTimestampsKeepSeconds() {
        // 秒=0 且带毫秒：OffsetDateTime.toString() 会输出 2026-11-27T21:55+08:00（丢掉 :00），
        // 状态页与秒级正则都会解析失败；固定格式必须始终输出 :ss。
        OffsetDateTime wholeMinute = OffsetDateTime.of(2026, 11, 27, 21, 55, 0, 987_000_000,
                ZoneOffset.ofHours(8));

        RouteService route = mock(RouteService.class);
        when(route.provider()).thenReturn("estimated");
        when(route.configured()).thenReturn(true);
        when(route.verified()).thenReturn(false);
        when(route.lastSuccessAt()).thenReturn(wholeMinute);
        WeatherService weather = mock(WeatherService.class);
        when(weather.provider()).thenReturn("unavailable");
        when(weather.lastSuccessAt()).thenReturn(wholeMinute);

        Map<String, Object> data = data(controller(route, weather));

        assertThat(data.get("amapLastVerifiedAt")).isEqualTo("2026-11-27T21:55:00+08:00");
        assertThat(data.get("weatherLastVerifiedAt")).isEqualTo("2026-11-27T21:55:00+08:00");
        // 毫秒仍然被截掉：解析回来等于原值去掉纳秒
        assertThat(OffsetDateTime.parse((String) data.get("amapLastVerifiedAt")))
                .isEqualTo(wholeMinute.truncatedTo(ChronoUnit.SECONDS));
    }

    @Test
    @DisplayName("MCP 时间戳：每个 server 自带最近验证成功/失败时间（从未发生为 null）")
    @SuppressWarnings("unchecked")
    void mcpServerTimestampsPerServer() {
        SystemController controller = controller(amap(false, false, null));
        OffsetDateTime verifiedAt = OffsetDateTime.of(2026, 11, 27, 21, 55, 2, 0,
                ZoneOffset.ofHours(8));
        OffsetDateTime failedAt = verifiedAt.minusMinutes(1);
        when(mcpToolBridge.status()).thenReturn(new McpToolBridge.McpStatusSnapshot(
                true, true, 2,
                List.of(
                        new McpToolBridge.McpServerStatus("amap", true, 1, null, 3, 0, 0, "closed",
                                null, null, verifiedAt, null),
                        new McpToolBridge.McpServerStatus("dead", false, 0, "connect timed out",
                                0, 0, 0, "closed", null, null, null, failedAt)),
                "connect timed out"));

        List<Map<String, Object>> servers = (List<Map<String, Object>>) data(controller).get("mcpServers");

        assertThat(servers).hasSize(2);
        assertThat(servers.get(0).get("lastVerifiedAt")).isEqualTo("2026-11-27T21:55:02+08:00");
        assertThat(servers.get(0).get("lastFailureAt")).isNull();
        // 未接入的 server：只有接入失败这一次真实验证，成功时间保持 null
        assertThat(servers.get(1).get("lastVerifiedAt")).isNull();
        assertThat(servers.get(1).get("lastFailureAt")).isEqualTo("2026-11-27T21:54:02+08:00");
        assertThat(servers.get(1).get("lastError")).isEqualTo("connect timed out");
    }
}
