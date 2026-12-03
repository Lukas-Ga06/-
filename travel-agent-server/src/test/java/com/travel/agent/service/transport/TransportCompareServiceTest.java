package com.travel.agent.service.transport;

import com.travel.agent.config.TransportProperties;
import com.travel.agent.exception.BusinessException;
import com.travel.agent.model.AmapRoute;
import com.travel.agent.model.TransportCompareResult;
import com.travel.agent.model.TransportOption;
import com.travel.agent.service.AmapDataService;
import com.travel.agent.service.CityGeoLocator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 交通对比的编排契约：两侧各自降级、失败不互相污染、人数口径与费用描述正确。
 * 火车侧与高德都是 mock（不触网，R6），真实解析与费用公式各自的测试在别处覆盖。
 */
class TransportCompareServiceTest {

    private static final LocalDate DATE = LocalDate.of(2026, 12, 10);

    private final TrainQueryService trainQueryService = mock(TrainQueryService.class);
    private final AmapDataService amapDataService = mock(AmapDataService.class);
    private final CityGeoLocator cityGeoLocator = mock(CityGeoLocator.class);

    @Test
    @DisplayName("两侧都可用：火车按人数乘票价，自驾 = 油费 + 过路费")
    void bothSidesAvailable() {
        stubTrain(new TrainQueryResult(List.of(trainOption()),
                TrainQueryResult.Status.AVAILABLE, null, Instant.now()));
        stubDriving(new AmapRoute(123_450, 7_200, List.of(), new BigDecimal("100")));

        TransportCompareResult result = service()
                .compare(new TransportCompareRequest("太原", "北京", DATE, 2));

        assertEquals(2, result.options().size());
        TransportOption train = result.options().get(0);
        assertEquals("train", train.type());
        assertEquals("G2512", train.name());
        assertEquals("太原南", train.fromStation());
        assertEquals("清河", train.toStation());
        assertEquals(227, train.durationMinutes());
        assertEquals(new BigDecimal("560"), train.estimatedCost(), "二等座 280 × 2 人");
        assertTrue(train.costDescription().contains("¥280 × 2 人"), train.costDescription());
        assertTrue(train.costDescription().contains("余票：有"), train.costDescription());
        assertEquals("mcp-train12306", train.dataSource());

        TransportOption driving = result.options().get(1);
        assertEquals("driving", driving.type());
        assertEquals(120, driving.durationMinutes(), "7200 秒 = 120 分钟");
        assertEquals(new BigDecimal("123.5"), driving.distanceKm());
        assertEquals(new BigDecimal("174.1"), driving.estimatedCost(), "油费 74.1 + 过路费 100");
        assertEquals("amap", driving.dataSource());
        assertTrue(driving.costDescription().contains("非实时结算"), driving.costDescription());

        assertEquals("available", result.train().status());
        assertEquals("available", result.driving().status());
        assertNull(result.train().hint());
    }

    @Test
    @DisplayName("未配置高德数据源：只降级自驾，火车照常返回")
    void missingAmapSourceDegradesDrivingOnly() {
        stubTrain(new TrainQueryResult(List.of(trainOption()),
                TrainQueryResult.Status.AVAILABLE, null, Instant.now()));
        when(amapDataService.routeAvailable()).thenReturn(false);

        TransportCompareResult result = service()
                .compare(new TransportCompareRequest("太原", "北京", DATE, 1));

        assertEquals(1, result.options().size());
        assertEquals("available", result.train().status());
        assertEquals("unavailable", result.driving().status());
        assertTrue(result.driving().hint().contains("未配置高德数据源"), result.driving().hint());
        verify(cityGeoLocator, never()).locateCity(anyString());
    }

    @Test
    @DisplayName("城市坐标定位失败：只降级自驾")
    void cityNotFoundDegradesDrivingOnly() {
        stubTrain(new TrainQueryResult(List.of(trainOption()),
                TrainQueryResult.Status.AVAILABLE, null, Instant.now()));
        when(amapDataService.routeAvailable()).thenReturn(true);
        when(cityGeoLocator.locateCity("太原")).thenReturn(null);

        TransportCompareResult result = service()
                .compare(new TransportCompareRequest("太原", "北京", DATE, 1));

        assertEquals(1, result.options().size());
        assertEquals("unavailable", result.driving().status());
        assertTrue(result.driving().hint().contains("无法定位出发城市"), result.driving().hint());
        verify(amapDataService, never()).driving(anyDouble(), anyDouble(), anyDouble(), anyDouble());
    }

    @Test
    @DisplayName("12306 未接入：火车状态是 not_configured（不是失败），自驾照常返回")
    void trainNotConfiguredStillReturnsDriving() {
        stubTrain(new TrainQueryResult(List.of(), TrainQueryResult.Status.UNAVAILABLE,
                "12306 车次服务未接入（MCP 未启用或 server 连接失败）", Instant.now()));
        stubDriving(new AmapRoute(100_000, 3_600, List.of(), null));

        TransportCompareResult result = service()
                .compare(new TransportCompareRequest("太原", "北京", DATE, 1));

        assertEquals(1, result.options().size());
        assertEquals("driving", result.options().get(0).type());
        assertEquals("not_configured", result.train().status(), "没配和坏了必须分开报");
        assertEquals("available", result.driving().status());
        assertEquals(new BigDecimal("60.0"), result.options().get(0).estimatedCost(), "过路费未知时只含油费");
    }

    @Test
    @DisplayName("这天没车是 no_results，不是 unavailable")
    void trainNoResultsIsNotFailure() {
        stubTrain(new TrainQueryResult(List.of(), TrainQueryResult.Status.NO_RESULTS,
                "该日期没有符合条件的车次", Instant.now()));
        stubDriving(new AmapRoute(100_000, 3_600, List.of(), new BigDecimal("50")));

        TransportCompareResult result = service()
                .compare(new TransportCompareRequest("太原", "北京", DATE, 1));

        assertEquals("no_results", result.train().status());
        assertEquals("available", result.driving().status());
        assertEquals(1, result.options().size());
    }

    @Test
    @DisplayName("入参不全直接 400，且不消耗任何外部调用")
    void invalidRequestIsRejectedBeforeAnyCall() {
        BusinessException error = assertThrows(BusinessException.class,
                () -> service().compare(new TransportCompareRequest(" ", "北京", DATE, 1)));

        assertEquals(400, error.getCode());
        verifyNoInteractions(trainQueryService, amapDataService, cityGeoLocator);
    }

    private TransportCompareService service() {
        return new TransportCompareService(trainQueryService, amapDataService, cityGeoLocator,
                new TransportCostCalculator(new TransportProperties()));
    }

    private void stubTrain(TrainQueryResult result) {
        when(trainQueryService.query("太原", "北京", DATE, TransportCompareService.TRAIN_LIMIT))
                .thenReturn(result);
    }

    private void stubDriving(AmapRoute route) {
        when(amapDataService.routeAvailable()).thenReturn(true);
        when(cityGeoLocator.locateCity("太原")).thenReturn(new double[]{37.87, 112.55});
        when(cityGeoLocator.locateCity("北京")).thenReturn(new double[]{39.90, 116.40});
        when(amapDataService.driving(anyDouble(), anyDouble(), anyDouble(), anyDouble())).thenReturn(route);
    }

    private static TrainOption trainOption() {
        return new TrainOption("G2512", "太原南", "清河", "06:38", "10:25", "03:47", 227, 280, "有",
                List.of(new TrainSeat("二等座", "ze", 280, "有")));
    }
}