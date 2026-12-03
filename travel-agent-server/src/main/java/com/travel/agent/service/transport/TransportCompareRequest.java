package com.travel.agent.service.transport;

import java.time.LocalDate;

/**
 * 交通对比请求。
 *
 * @param passengers 同行人数，用于把火车票价换算成总价；&lt;=0 按 1 人处理
 */
public record TransportCompareRequest(String departure, String destination, LocalDate travelDate,
                                      int passengers) {

    public TransportCompareRequest {
        passengers = Math.max(1, passengers);
    }
}