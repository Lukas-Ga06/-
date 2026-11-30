package com.travel.agent.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** 球面距离工具：只钉住口径（km、对称、零距离），不锁具体小数位 */
class GeoUtilsTest {

    @Test
    @DisplayName("同一点距离为 0；距离对称")
    void zeroAndSymmetric() {
        assertThat(GeoUtils.haversineKm(39.9, 116.4, 39.9, 116.4)).isZero();
        double forward = GeoUtils.haversineKm(39.9042, 116.4074, 31.2304, 121.4737);
        double backward = GeoUtils.haversineKm(31.2304, 121.4737, 39.9042, 116.4074);
        assertThat(forward).isCloseTo(backward, org.assertj.core.data.Offset.offset(1e-9));
    }

    @Test
    @DisplayName("北京→上海约 1067km（球面直线估算，允许 ±8%）")
    void beijingToShanghai() {
        double km = GeoUtils.haversineKm(39.9042, 116.4074, 31.2304, 121.4737);
        assertThat(km).isBetween(980.0, 1150.0);
    }
}