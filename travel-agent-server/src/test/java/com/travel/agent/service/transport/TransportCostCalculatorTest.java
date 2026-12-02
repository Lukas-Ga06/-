package com.travel.agent.service.transport;

import com.travel.agent.config.TransportProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 自驾费用估算的口径测试：油费公式、估算参数必须出现在描述里、过路费缺失不能被当成 0 元。
 */
class TransportCostCalculatorTest {

    private static TransportCostCalculator calculator(double consumption, double price) {
        TransportProperties properties = new TransportProperties();
        properties.setFuelConsumptionPer100Km(consumption);
        properties.setFuelPricePerLiter(price);
        return new TransportCostCalculator(properties);
    }

    @Test
    @DisplayName("100km + 过路费 100：油费 60、合计 160")
    void fuelAndTollAreSummed() {
        TransportCostCalculator.DrivingCost cost = calculator(7.5, 8.0)
                .estimate(100_000, new BigDecimal("100"));

        assertEquals(new BigDecimal("100.0"), cost.distanceKm());
        assertEquals(new BigDecimal("60.0"), cost.fuel());
        assertEquals(new BigDecimal("100"), cost.tolls());
        assertEquals(new BigDecimal("160.0"), cost.total());
        assertTrue(cost.description().contains("7.5L/100km"), cost.description());
        assertTrue(cost.description().contains("¥8/L"), cost.description());
        assertTrue(cost.description().contains("过路费 ¥100"), cost.description());
        assertTrue(cost.description().contains("非实时结算"), cost.description());
    }

    @Test
    @DisplayName("过路费未知：合计只含油费，并且明确标注不可用")
    void unknownTollsAreNotTreatedAsZero() {
        TransportCostCalculator.DrivingCost cost = calculator(7.5, 8.0).estimate(12345, null);

        assertNull(cost.tolls());
        assertEquals(new BigDecimal("7.4"), cost.fuel());
        assertEquals(new BigDecimal("7.4"), cost.total());
        assertTrue(cost.description().contains("过路费不可用"), cost.description());
        assertFalse(cost.description().contains("过路费 ¥0"), "不能把未知写成 0 元");
    }

    @Test
    @DisplayName("估算参数可配：改成 6L/100km 与 7.5 元/L 后油费按新值算")
    void parametersAreConfigurable() {
        TransportCostCalculator.DrivingCost cost = calculator(6.0, 7.5).estimate(100_000, null);

        assertEquals(new BigDecimal("45.0"), cost.fuel());
        assertTrue(cost.description().contains("6L/100km"), cost.description());
        assertTrue(cost.description().contains("¥7.5/L"), cost.description());
    }
}