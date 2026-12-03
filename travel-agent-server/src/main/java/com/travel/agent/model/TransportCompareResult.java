package com.travel.agent.model;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * 一次交通对比的结果：选项 + 三侧 provider 状态 + 查询时间。
 *
 * <p>选项可能只来自部分侧（其余侧不可用或按门控未查询），此时 {@code options} 不空、对应 provider 状态
 * 是 unavailable/error/not_called；三侧都不可用时 {@code options} 为空，前端据状态给「稍后重试」
 * 而不是空白卡。航班侧只提供动态（准点、状态），不提供可预订的票价库存。
 */
public record TransportCompareResult(
        String departure,
        String destination,
        LocalDate travelDate,
        int passengers,
        List<TransportOption> options,
        ProviderStatus train,
        ProviderStatus driving,
        ProviderStatus flight,
        Instant queriedAt
) {
    /** AgentPlan.extras 里交通对比的键：规划、确认与 SSE 三处共用这一个字符串 */
    public static final String EXTRA_KEY = "transport";

    public TransportCompareResult {
        options = options == null ? List.of() : List.copyOf(options);
    }

    /** 没有航班侧时的旧构造器（flight 为 null）：只服务尚未接入航班的调用方 */
    public TransportCompareResult(String departure, String destination, LocalDate travelDate, int passengers,
                                  List<TransportOption> options, ProviderStatus train, ProviderStatus driving,
                                  Instant queriedAt) {
        this(departure, destination, travelDate, passengers, options, train, driving, null, queriedAt);
    }
}