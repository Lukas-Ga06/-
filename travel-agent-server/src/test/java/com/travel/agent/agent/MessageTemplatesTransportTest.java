package com.travel.agent.agent;

import com.travel.agent.model.ProviderState;
import com.travel.agent.model.ProviderStatus;
import com.travel.agent.model.TransportCompareResult;
import com.travel.agent.model.TransportOption;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 交通摘要的文案契约：数字与口径必须来自查询结果，失败只写「暂无数据 + 原因」，
 * 并且火车数字必须带「以 12306 为准」的时效提示。
 */
class MessageTemplatesTransportTest {

    private static final LocalDate DATE = LocalDate.of(2026, 12, 10);

    @Test
    @DisplayName("有车次与自驾：车次、票价口径、油费参数与时效提示都在")
    void availableSidesAreExplainedWithFacts() {
        TransportCompareResult result = new TransportCompareResult("太原", "北京", DATE, 2,
                List.of(
                        train("G2512", "太原南", "清河", "06:38", "10:25", 227,
                                new BigDecimal("560"), "二等座 ¥280 × 2 人（余票：有）"),
                        driving()),
                ProviderStatus.of("train", ProviderState.AVAILABLE, null),
                ProviderStatus.of("driving", ProviderState.AVAILABLE, null),
                Instant.now());

        String text = MessageTemplates.transportSummary(result);

        assertTrue(text.contains("交通对比（太原 → 北京"), text);
        assertTrue(text.contains("2 人"), text);
        assertTrue(text.contains("G2512 太原南 06:38→清河 10:25"), text);
        assertTrue(text.contains("二等座 ¥280 × 2 人（余票：有）"), text);
        assertTrue(text.contains("油费估算 ¥74.1"), text);
        assertTrue(text.contains("以 12306 为准"), text);
    }

    @Test
    @DisplayName("两侧都不可用：只写暂无数据 + 原因，不出现任何票价/用时数字")
    void unavailableSidesSayWhyWithoutNumbers() {
        TransportCompareResult result = new TransportCompareResult("太原", "北京", DATE, 1,
                List.of(),
                ProviderStatus.of("train", ProviderState.NOT_CONFIGURED, "12306 车次服务未接入（MCP 未启用或 server 连接失败）"),
                ProviderStatus.of("driving", ProviderState.UNAVAILABLE, "未配置高德数据源"),
                Instant.now());

        String text = MessageTemplates.transportSummary(result);

        assertTrue(text.contains("火车：暂无数据（12306 车次服务未接入"), text);
        assertTrue(text.contains("自驾：暂无数据（未配置高德数据源）"), text);
        assertFalse(text.contains("二等座"), "没有车次时不能编票价");
        assertFalse(text.contains("以 12306 为准"), "没有查询结果时不该出现时效提示");
    }

    private static TransportOption train(String code, String from, String to, String depart, String arrive,
                                         int minutes, BigDecimal cost, String description) {
        return new TransportOption("train", code, from, to, depart, arrive, minutes, cost, description,
                null, "mcp-train12306", true, null, Instant.now());
    }

    private static TransportOption driving() {
        return new TransportOption("driving", "太原 → 北京 自驾", null, null, null, null, 120,
                new BigDecimal("174.1"),
                "约 123.5 km；油费估算 ¥74.1（7.5L/100km × ¥8/L）＋过路费 ¥100；估算参数，非实时结算",
                new BigDecimal("123.5"), "amap", true, null, Instant.now());
    }
}