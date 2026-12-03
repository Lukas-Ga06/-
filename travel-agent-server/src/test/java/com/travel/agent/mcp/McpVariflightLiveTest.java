package com.travel.agent.mcp;

import com.travel.agent.service.transport.FlightOption;
import com.travel.agent.service.transport.FlightQueryResult;
import com.travel.agent.service.transport.FlightQueryService;
import com.travel.agent.tool.AgentTool;
import com.travel.agent.tool.ToolRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.time.LocalDate;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 飞常准航班动态的**真实调用验收**（人工按需运行，不进 CI）：默认 skipped，不触网（R6）。
 *
 * <p>补的是 {@code FlightQueryServiceTest} 证明不了的那一段：真实 Key、真实 streamable HTTP、
 * 真实 Python dict repr 返回 → {@link com.travel.agent.service.transport.PythonLiterals} 解析
 * → {@link FlightQueryService} 五态映射。Key 只从环境变量读，不回显（R7）。
 *
 * <pre>
 * MCP_IT=true MCP_ENABLED=true MCP_VARIFLIGHT_ENABLED=true VARIFLIGHT_API_KEY=… \
 *   mvn -B -Dtest=McpVariflightLiveTest -DfailIfNoTests=false test
 * </pre>
 *
 * <p><b>计费</b>：正常查询 50 credits/次（1 credit = ¥0.01），本类只发起一次真实查询；
 * 无结果、参数错误、Key 无效与配额拒绝由 {@code FlightQueryServiceTest} /
 * {@code .tools/variflight-probe} 覆盖，不在本类重复烧额度。
 */
@EnabledIfEnvironmentVariable(named = "MCP_IT", matches = "true")
@SpringBootTest
@ActiveProfiles("test")
class McpVariflightLiveTest {

    /** 远端工具 searchFlightsByDepArr 注册后的名字（sanitize 后全小写、无下划线） */
    private static final String TOOL_NAME = "mcp_variflight_searchflightsbydeparr";

    @Autowired
    private ToolRegistry toolRegistry;

    @Autowired
    private FlightQueryService flightQueryService;

    @Test
    @DisplayName("飞常准工具已注册且只读：注册闸门放行写工具才算接线成功")
    void flightsToolIsRegisteredAndReadOnly() {
        AgentTool tool = toolRegistry.get(TOOL_NAME);
        assertThat(tool).as("未注册 %s：检查 MCP_ENABLED / MCP_VARIFLIGHT_ENABLED / VARIFLIGHT_API_KEY", TOOL_NAME)
                .isNotNull();
        assertThat(tool.readOnly()).as("MCP 工具必须只读，注册闸门才放行").isTrue();
    }

    @Test
    @DisplayName("真实查询：上海 → 北京 明日航班返回可展示字段，时刻可解析")
    void realQueryReturnsFlights() {
        LocalDate date = LocalDate.now(ZoneId.of("Asia/Shanghai")).plusDays(1);
        FlightQueryResult result = flightQueryService.query("上海", "北京", date, 5);

        assertThat(result.status())
                .as("真实查询状态（hint=%s）", result.hint())
                .isEqualTo(FlightQueryResult.Status.AVAILABLE);
        assertThat(result.options()).as("上海→北京 明日应有直飞航班").isNotEmpty()
                .hasSizeLessThanOrEqualTo(5);
        assertThat(result.queriedAt()).isNotNull();

        for (FlightOption option : result.options()) {
            assertThat(option.flightNo()).as("航班号").isNotBlank();
            assertThat(option.depAirport()).as("出发机场").isNotBlank();
            assertThat(option.arrAirport()).as("到达机场").isNotBlank();
            assertThat(option.departTime()).as("计划起飞 HH:mm").matches("\\d{2}:\\d{2}");
            assertThat(option.arriveTime()).as("计划到达 HH:mm").matches("\\d{2}:\\d{2}");
            assertThat(option.durationMinutes()).as("计划时长必须为正").isPositive();
        }

        FlightOption first = result.options().get(0);
        System.out.printf("[mcp-it] variflight %s %s→%s %s-%s %s %s，共 %d 条（已脱敏，不写证据文件）%n",
                first.flightNo(), first.depAirport(), first.arrAirport(), first.departTime(),
                first.arriveTime(), first.flightState(), first.aircraftType(), result.options().size());
    }
}