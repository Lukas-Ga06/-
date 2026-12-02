package com.travel.agent.service.transport;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * 一次交通对比的结果：选项 + 两侧 provider 状态 + 查询时间。
 *
 * <p>选项可能只来自一侧（另一侧不可用），此时 {@code options} 不空、对应 provider 状态
 * 是 unavailable/error；两侧都不可用时 {@code options} 为空，前端据状态给「稍后重试」而不是空白卡。
 */
public record TransportCompareResult(
        String departure,
        String destination,
        LocalDate travelDate,
        int passengers,
        List<TransportOption> options,
        ProviderStatus train,
        ProviderStatus driving,
        Instant queriedAt
) {
    public TransportCompareResult {
        options = options == null ? List.of() : List.copyOf(options);
    }
}