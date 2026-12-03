package com.travel.agent.service.transport;

/**
 * 一个航班选项（只保留摘要字段，不含票价与库存）。
 *
 * <p>字段取自飞常准 searchFlightsByDepArr 的真实返回（2026-12-03 探针）：
 * FlightNo / FlightCompany / ftype / FlightDepAirport / FlightArrAirport /
 * FlightDeptimePlanDate / FlightArrtimePlanDate / FlightState / OntimeRate。
 * 时刻只保留 HH:mm 文本，日期由查询条件本身给出，前端不重算。
 *
 * @param durationMinutes 计划到达 - 计划起飞；时刻无法解析时为 0（不编造时长）
 */
public record FlightOption(
        String flightNo,
        String airline,
        String aircraftType,
        String depAirport,
        String arrAirport,
        String departTime,
        String arriveTime,
        String flightState,
        String ontimeRate,
        int durationMinutes
) {
}