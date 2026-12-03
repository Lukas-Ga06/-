package com.travel.agent.service.transport;

import java.time.Instant;
import java.util.List;

/**
 * 车次查询结果。
 *
 * <p>五态与方案 §3.5 一致，关键是别把三种情况混成一个「失败」：
 * <ul>
 *   <li>{@link Status#NO_RESULTS}：查询成功，这天就是没有符合条件车次（不是故障，可换条件重试）；</li>
 *   <li>{@link Status#INVALID_REQUEST}：城市/车站识别不了（服务端把这类错误放在成功的调用文本里）；</li>
 *   <li>{@link Status#UNAVAILABLE}：服务没接入、被限流熔断或远端失败——快速降级，不排队重试。</li>
 * </ul>
 *
 * @param queriedAt 数据查询时间；前端据此展示时效，不把历史结果当实时
 */
public record TrainQueryResult(List<TrainOption> options, Status status, String hint, Instant queriedAt) {

    public enum Status {
        AVAILABLE,
        NO_RESULTS,
        UNAVAILABLE,
        INVALID_REQUEST,
        UNKNOWN
    }

    public TrainQueryResult {
        options = options == null ? List.of() : List.copyOf(options);
    }

    static TrainQueryResult noResults(String hint) {
        return new TrainQueryResult(List.of(), Status.NO_RESULTS, hint, Instant.now());
    }

    static TrainQueryResult unavailable(String hint) {
        return new TrainQueryResult(List.of(), Status.UNAVAILABLE, hint, Instant.now());
    }

    static TrainQueryResult invalidRequest(String hint) {
        return new TrainQueryResult(List.of(), Status.INVALID_REQUEST, hint, Instant.now());
    }

    static TrainQueryResult unknown(String hint) {
        return new TrainQueryResult(List.of(), Status.UNKNOWN, hint, Instant.now());
    }
}