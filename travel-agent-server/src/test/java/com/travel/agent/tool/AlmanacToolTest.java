package com.travel.agent.tool;

import com.travel.agent.model.almanac.AlmanacInfo;
import com.travel.agent.service.almanac.AlmanacService;
import com.travel.agent.tool.impl.AlmanacTool;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * query_almanac 的工具契约：只读、参数可省略、结果与黄历服务一致；
 * 写工具不得借它混进注册表（R1）。
 */
class AlmanacToolTest {

    private final AlmanacService service = new AlmanacService();
    private final AlmanacTool tool = new AlmanacTool(service);

    @Test
    @DisplayName("只读工具 + date 可选参数")
    void isReadOnlyWithOptionalDate() {
        assertThat(tool.getName()).isEqualTo("query_almanac");
        assertThat(tool.readOnly()).isTrue();
        assertThat(tool.getRiskLevel()).isEqualTo(RiskLevel.LOW);
        assertThat(tool.getParameters()).singleElement()
                .satisfies(parameter -> {
                    assertThat(parameter.name()).isEqualTo("date");
                    assertThat(parameter.required()).isFalse();
                });
    }

    @Test
    @DisplayName("指定日期返回对应黄历")
    void executesWithDate() {
        AlmanacInfo info = (AlmanacInfo) tool.execute(Map.of("date", "2026-12-03"));

        assertThat(info.solarDate()).isEqualTo(LocalDate.of(2026, 12, 3));
        assertThat(info.lunarDate()).isEqualTo("二〇二六年十月廿五");
        assertThat(info.travelAdvice()).isEqualTo("宜出行");
    }

    @Test
    @DisplayName("省略 date 默认查今天")
    void defaultsToToday() {
        LocalDate before = LocalDate.now();
        AlmanacInfo info = (AlmanacInfo) tool.execute(Map.of());
        LocalDate after = LocalDate.now();

        assertThat(info.solarDate()).isBetween(before, after);
    }

    @Test
    @DisplayName("非法日期直接失败，由上层落失败追踪")
    void rejectsInvalidDate() {
        assertThatThrownBy(() -> tool.execute(Map.of("date", "2026-13-01")))
                .isInstanceOf(DateTimeParseException.class);
    }

    @Test
    @DisplayName("注册表接受只读的 query_almanac，拒绝写工具")
    void registerAcceptsOnlyReadOnlyTool() {
        AgentTool writeTool = mock(AgentTool.class);
        when(writeTool.getName()).thenReturn("write_almanac");
        when(writeTool.readOnly()).thenReturn(false);

        ToolRegistry registry = new ToolRegistry(List.of(tool, writeTool));

        assertThat(registry.get("query_almanac")).isSameAs(tool);
        assertThat(registry.get("write_almanac")).isNull();
    }
}