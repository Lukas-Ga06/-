package com.travel.agent.agent;

import com.travel.agent.dto.AgentDtos;
import com.travel.agent.model.almanac.AlmanacInfo;
import com.travel.agent.service.almanac.AlmanacService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 黄历进入方案文案与确认载荷的边界：没有出发日期不调用服务；黄历计算失败只省略摘要与卡片、
 * 不阻断方案；有黄历时文案摘要与 confirmation.almanac 共用同一份结果。
 */
class AgentEngineAlmanacTest {

    private static final LocalDate DATE = LocalDate.of(2026, 12, 3);

    private static AlmanacInfo info() {
        return new AlmanacInfo(DATE, "二〇二六年十月廿五", "丙午年 己亥月 辛亥日",
                List.of("祭祀", "出行"), List.of("开市"), "宜出行",
                AlmanacService.SOURCE, AlmanacService.DISCLAIMER);
    }

    /** 与 ExecutorAgent 产出的预览同形：确认载荷已存在，黄历由引擎补挂 */
    private static AgentDtos.AgentResult preview() {
        return AgentDtos.AgentResult.builder()
                .planId("plan-1")
                .status(AgentDtos.STATUS_NEED_CONFIRMATION)
                .message("原文案")
                .confirmation(AgentDtos.ConfirmationRequest.builder().planId("plan-1").build())
                .build();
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

    @Test
    @DisplayName("有出发日期：confirmation 挂上同一份黄历，文案与卡片同源")
    void confirmationCarriesAlmanac() {
        AlmanacService service = mock(AlmanacService.class);
        when(service.forDate(DATE)).thenReturn(info());

        AlmanacInfo almanac = AgentEngine.resolveAlmanac(DATE, service);
        AgentDtos.AgentResult preview = preview();
        AgentEngine.attachAlmanac(preview, almanac);

        assertThat(almanac).isEqualTo(info());
        assertThat(preview.getConfirmation().getAlmanac()).isSameAs(almanac);
        assertThat(AgentEngine.appendAlmanac("原文案", almanac))
                .contains("黄历参考（2026年12月3日）").contains(AlmanacService.DISCLAIMER);
    }

    @Test
    @DisplayName("没有出发日期：confirmation 不带 almanac，也不渲染空壳")
    void confirmationHasNoAlmanacWithoutDate() {
        AlmanacService service = mock(AlmanacService.class);

        AlmanacInfo almanac = AgentEngine.resolveAlmanac(null, service);
        AgentDtos.AgentResult preview = preview();
        AgentEngine.attachAlmanac(preview, almanac);

        verifyNoInteractions(service);
        assertThat(almanac).isNull();
        assertThat(preview.getConfirmation().getAlmanac()).isNull();
    }

    @Test
    @DisplayName("黄历计算失败：方案照常，confirmation 不带 almanac")
    void failureDoesNotBlockConfirmation() {
        AlmanacService service = mock(AlmanacService.class);
        when(service.forDate(any())).thenThrow(new IllegalStateException("历法数据异常"));

        AlmanacInfo almanac = AgentEngine.resolveAlmanac(DATE, service);
        AgentDtos.AgentResult preview = preview();
        AgentEngine.attachAlmanac(preview, almanac);

        assertThat(almanac).isNull();
        assertThat(preview.getStatus()).isEqualTo(AgentDtos.STATUS_NEED_CONFIRMATION);
        assertThat(preview.getMessage()).isEqualTo("原文案");
        assertThat(preview.getConfirmation().getAlmanac()).isNull();
    }

    @Test
    @DisplayName("没有 confirmation 时挂黄历不抛异常，也不凭空造一个确认载荷")
    void attachWithoutConfirmationIsNoop() {
        AgentDtos.AgentResult preview = AgentDtos.AgentResult.builder()
                .status(AgentDtos.STATUS_COMPLETED)
                .message("已完成")
                .build();

        assertThatCode(() -> AgentEngine.attachAlmanac(preview, info())).doesNotThrowAnyException();
        assertThat(preview.getConfirmation()).isNull();
    }
}