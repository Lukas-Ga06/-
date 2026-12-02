package com.travel.agent.service.transport;

import java.util.List;

/**
 * 12306 车次查询的一条结果。
 *
 * <p>同一趟车可能出现多条：同一城市的不同到达站（如北京北 / 清河）到达时间不同，票价也可能不同。
 * 因此这里<b>不按车次去重</b>，展示时以「车次 + 到达站」区分，避免把真实的到站选择抹掉。
 *
 * @param secondClassPriceYuan 二等座单价（元）；没有二等座时取最低票价，取不到为 0
 * @param secondClassRemaining 二等座余票原始文本（"有"/"无"/数字）；无二等座为空串
 */
public record TrainOption(
        String trainCode,
        String departureStation,
        String arrivalStation,
        String departureTime,
        String arrivalTime,
        String duration,
        int durationMinutes,
        int secondClassPriceYuan,
        String secondClassRemaining,
        List<TrainSeat> seats
) {
    public TrainOption {
        seats = seats == null ? List.of() : List.copyOf(seats);
    }
}