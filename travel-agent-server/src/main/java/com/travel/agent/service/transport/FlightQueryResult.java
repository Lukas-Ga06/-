package com.travel.agent.service.transport;

import java.time.Instant;
import java.util.List;

/**
 * 航班动态查询结果。
 *
 * <p>与 {@link TrainQueryResult} 同构的五态：关键仍是区分「查过了没有航班」（NO_RESULTS）
 * 与「服务不可用」（UNAVAILABLE）。飞常准的「无结果」是成功调用 + data 里 error_code=10，
 * 不是 isError，误当成故障会白触发熔断。
 *
 * @param queriedAt 数据查询时间；航班动态有时效性，前端必须展示
 */
public record FlightQueryResult(List<FlightOption> options, Status status, String hint, Instant queriedAt) {

    public enum Status {
        AVAILABLE,
        NO_RESULTS,
        UNAVAILABLE,
        INVALID_REQUEST,
        UNKNOWN
    }

    public FlightQueryResult {
        options = options == null ? List.of() : List.copyOf(options);
    }

    static FlightQueryResult noResults(String hint) {
        return new FlightQueryResult(List.of(), Status.NO_RESULTS, hint, Instant.now());
    }

    static FlightQueryResult unavailable(String hint) {
        return new FlightQueryResult(List.of(), Status.UNAVAILABLE, hint, Instant.now());
    }

    static FlightQueryResult invalidRequest(String hint) {
        return new FlightQueryResult(List.of(), Status.INVALID_REQUEST, hint, Instant.now());
    }

    static FlightQueryResult unknown(String hint) {
        return new FlightQueryResult(List.of(), Status.UNKNOWN, hint, Instant.now());
    }
}