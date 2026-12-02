package com.travel.agent.service.transport;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * 统一的交通选项（火车 / 自驾共用一套结构，前端按 type 渲染）。
 *
 * <p>火车专有字段（{@code fromStation/toStation/departTime/arriveTime}）对自驾为 null；
 * 自驾专有 {@code distanceKm} 对火车为 null。用类型 + 可空字段而不是 sealed 子类，
 * 是因为它要直接进 SSE payload 与前端类型：一个扁平结构比多态序列化更好消费。
 *
 * @param estimatedCost   估算总价（元）；火车 = 二等座单价 × 人数，自驾 = 油费 + 过路费（过路费不可用时只含油费）
 * @param costDescription 费用口径说明，必须带出来给用户看——票价席别、估算参数、是否含过路费都在这里
 * @param dataSource      mcp-train12306 / amap
 * @param available       该选项是否可用；不可用详情看结果里的 provider 状态
 * @param queriedAt       数据查询时间，前端据此展示时效
 */
public record TransportOption(
        String type,
        String name,
        String fromStation,
        String toStation,
        String departTime,
        String arriveTime,
        Integer durationMinutes,
        BigDecimal estimatedCost,
        String costDescription,
        BigDecimal distanceKm,
        String dataSource,
        boolean available,
        String unavailableReason,
        Instant queriedAt
) {
}