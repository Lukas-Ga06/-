package com.travel.agent;

import com.travel.agent.agent.AgentContext;
import com.travel.agent.agent.AgentEngine;
import com.travel.agent.agent.IntentResult;
import com.travel.agent.dto.AgentDtos;
import com.travel.agent.support.IntegrationTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 黄历接入规划文案：有出发日期时追加本地黄历摘要，并保持原有确认流程。
 * 测试 profile 不联网（R6），黄历完全由 lunar-java 本地计算。
 */
class AlmanacPlanningMessageTest extends IntegrationTestSupport {

    @Autowired
    private AgentEngine agentEngine;

    @Test
    @DisplayName("规划消息带出发日期：追加黄历参考，确认流程照常生成")
    void planMessageCarriesAlmanac() throws Exception {
        Account account = registerNew();
        LocalDate start = LocalDate.now().plusDays(20);

        AgentContext ctx = new AgentContext();
        ctx.setUserId(account.id());
        ctx.setUsername(account.username());
        ctx.setSessionId(UUID.randomUUID().toString());
        ctx.setMessage("帮我规划上海三日游，" + start + "出发，2人，预算3000元");

        AgentDtos.AgentResult result = agentEngine.handle(ctx);

        assertThat(result.getIntent()).isEqualTo(IntentResult.PLAN_TRIP);
        assertThat(result.getStatus()).isEqualTo(AgentDtos.STATUS_NEED_CONFIRMATION);
        assertThat(result.getMessage())
                .contains("黄历参考（" + start.format(DateTimeFormatter.ofPattern("yyyy年M月d日")) + "）")
                .contains("传统文化参考");
        assertThat(result.getConfirmation()).isNotNull();
    }
}