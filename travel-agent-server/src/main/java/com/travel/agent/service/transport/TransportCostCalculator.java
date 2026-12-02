package com.travel.agent.service.transport;

import com.travel.agent.config.TransportProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 自驾费用估算：油费 = 距离 × 百公里油耗 × 油价，过路费用高德返回的真实值。
 *
 * <p>过路费为 {@code null} 时只报油费，并在描述里明确「不含过路费」——把未知当成 0 元会让
 * 「这条路线不收费」与「没拿到数据」混为一谈，费用对比随之失真。
 */
@Component
@RequiredArgsConstructor
public class TransportCostCalculator {

    private final TransportProperties properties;

    /**
     * @param distanceMeters 高德返回的驾车距离（米）
     * @param tolls          高德返回的过路费（元）；{@code null} 表示不可用
     */
    public DrivingCost estimate(double distanceMeters, BigDecimal tolls) {
        BigDecimal km = BigDecimal.valueOf(Math.max(0, distanceMeters))
                .divide(BigDecimal.valueOf(1000), 1, RoundingMode.HALF_UP);
        BigDecimal fuel = km.multiply(BigDecimal.valueOf(properties.getFuelConsumptionPer100Km()))
                .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP)
                .multiply(BigDecimal.valueOf(properties.getFuelPricePerLiter()))
                .setScale(1, RoundingMode.HALF_UP);
        BigDecimal total = tolls == null ? fuel : fuel.add(tolls).setScale(1, RoundingMode.HALF_UP);
        return new DrivingCost(km, fuel, tolls, total, describe(km, fuel, tolls));
    }

    private String describe(BigDecimal km, BigDecimal fuel, BigDecimal tolls) {
        String params = trim(properties.getFuelConsumptionPer100Km()) + "L/100km × ¥"
                + trim(properties.getFuelPricePerLiter()) + "/L";
        String distance = "约 " + km.stripTrailingZeros().toPlainString() + " km";
        String fuelText = "油费估算 ¥" + fuel.toPlainString() + "（" + params + "）";
        if (tolls == null) {
            return distance + "；" + fuelText + "；过路费不可用（高德未返回），合计不含过路费";
        }
        return distance + "；" + fuelText + "＋过路费 ¥" + tolls.toPlainString() + "；估算参数，非实时结算";
    }

    private static String trim(double value) {
        return BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
    }

    /**
     * 距离（km）、油费、过路费（null = 不可用）、合计（过路费可用时含过路费，否则只含油费）。
     */
    public record DrivingCost(BigDecimal distanceKm, BigDecimal fuel, BigDecimal tolls,
                              BigDecimal total, String description) {
    }
}