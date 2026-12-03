package com.travel.agent.agent;

import com.travel.agent.model.almanac.AlmanacInfo;
import com.travel.agent.service.almanac.AlmanacService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 黄历接入方案文案的两条边界：没有出发日期不调用服务；黄历计算失败只省略摘要、不阻断方案。
 */
class AgentEngineAlmanacTest {

    private static final LocalDate DATE = LocalDate.of(2026, 12, 3);

    private static AlmanacInfo info() {
        return new AlmanacInfo(DATE, "二〇二六年十月廿五", "丙午年 己亥月 辛亥日",
                List.of("祭祀", "出行"), List.of("开市"), "宜出行",
                AlmanacService.SOURCE, AlmanacService.DISCLAIMER);
    }

    @Test
    @DisplayName("没有出发日期：不调用黄历服务，原文案不变")
    void doesNotCallServiceWithoutDate() {
        AlmanacService service = mock(AlmanacService.class);

        String message = AgentEngine.appendAlmanac("原文案", null, service);

        assertThat(message).isEqualTo("原文案");
        verifyNoInteractions(service);
    }

    @Test
    @DisplayName("黄历计算失败：只省略摘要，方案文案照常返回")
    void failureDoesNotBlockMessage() {
        AlmanacService service = mock(AlmanacService.class);
        when(service.forDate(any())).thenThrow(new IllegalStateException("历法数据异常"));

        String message = AgentEngine.appendAlmanac("原文案", DATE, service);

        assertThat(message).isEqualTo("原文案");
    }

    @Test
    @DisplayName("有黄历：摘要追加在原文案之后")
    void appendsSummary() {
        AlmanacService service = mock(AlmanacService.class);
        when(service.forDate(DATE)).thenReturn(info());

        String message = AgentEngine.appendAlmanac("原文案", DATE, service);

        assertThat(message).startsWith("原文案\n").contains("黄历参考（2026年12月3日）")
                .contains("宜出行").contains(AlmanacService.DISCLAIMER);
    }
}