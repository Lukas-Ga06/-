package com.travel.agent.service.transport;

/**
 * 一个席别的票价与余票。
 *
 * <p>{@code remaining} 保留 12306 的原始文本（"有" / "无" / 数字），不在这里转成库存数：
 * "有" 不是确定数量，转成数字等于伪造精度。
 */
public record TrainSeat(String name, String shortName, int priceYuan, String remaining) {
}