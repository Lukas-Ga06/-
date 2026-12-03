package com.travel.agent.service.transport;

import com.travel.agent.config.TransportProperties;
import com.travel.agent.exception.BusinessException;
import com.travel.agent.model.AmapRoute;
import com.travel.agent.model.TransportCompareResult;
import com.travel.agent.model.TransportOption;
import com.travel.agent.service.AmapDataService;
import com.travel.agent.service.CityGeoLocator;
import org.junit.jupiter.api.BeforeEach;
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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 交通对比的编排契约：三侧各自降级、失败不互相污染、人数口径与费用描述正确。
 * 火车/航班/高德都是 mock（不触网，R6），真实解析与费用公式各自的测试在别处覆盖。
 */
class TransportCompareServiceTest {

    private static final LocalDate DATE = LocalDate.of(2026, 12, 10);

    private final TrainQueryService trainQueryService = mock(TrainQueryService.class);
    private final FlightQueryService flightQueryService = mock(FlightQueryService.class);
    private final AmapDataService amapDataService = mock(AmapDataService.class);
    private final CityGeoLocator cityGeoLocator = mock(CityGeoLocator.class);

    /** 默认：航班服务未接入。个别用例覆盖成可用/无结果 */
    @BeforeEach
    void defaultFlightNotConfigured() {
        when(flightQueryService.query(anyString(), anyString(), any(), anyInt()))
                .thenReturn(new FlightQueryResult(List.of(), FlightQueryResult.Status.UNAVAILABLE,
                        "航班服务未接入（MCP 未启用或 variflight 连接失败）", Instant.now()));
    }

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
        // 太原→北京约 400 km 且火车有结果：按门控不查航班，不花按次计费的钱
        assertEquals("not_called", result.flight().status());
        verify(flightQueryService, never()).query(anyString(), anyString(), any(), anyInt());
    }

    @Test
    @DisplayName("未配置高德数据源：只降级自驾，火车与航班状态不受影响")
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
        verify(amapDataService, never()).driving(anyDouble(), anyDouble(), anyDouble(), anyDouble());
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
        verifyNoInteractions(trainQueryService, flightQueryService, amapDataService, cityGeoLocator);
    }

    @Test
    @DisplayName("火车没结果：航班照常查询（不受短途门控），选项进入对比列表")
    void noTrainStillQueriesFlight() {
        stubTrain(new TrainQueryResult(List.of(), TrainQueryResult.Status.NO_RESULTS,
                "该日期没有符合条件的车次", Instant.now()));
        stubDriving(new AmapRoute(1_200_000, 43_200, List.of(), new BigDecimal("500")));
        when(flightQueryService.query("太原", "北京", DATE, TransportCompareService.FLIGHT_LIMIT))
                .thenReturn(new FlightQueryResult(List.of(flightOption()),
                        FlightQueryResult.Status.AVAILABLE, null, Instant.now()));

        TransportCompareResult result = service()
                .compare(new TransportCompareRequest("太原", "北京", DATE, 1));

        assertEquals(2, result.options().size(), "航班 + 自驾");
        TransportOption flight = result.options().get(0);
        assertEquals("flight", flight.type());
        assertEquals("HU7614", flight.name());
        assertEquals("上海浦东", flight.fromStation());
        assertEquals("07:25", flight.departTime());
        assertEquals(145, flight.durationMinutes());
        assertNull(flight.estimatedCost(), "航班动态不含票价：不能填 0 假装免费");
        assertTrue(flight.costDescription().contains("不含票价"), flight.costDescription());
        assertTrue(flight.costDescription().contains("准点率：100.00%"), flight.costDescription());
        assertEquals("mcp-variflight", flight.dataSource());
        assertEquals("available", result.flight().status());
    }

    @Test
    @DisplayName("航班无结果：no_results 不是故障，火车与自驾不受影响")
    void flightNoResultsIsNotFailure() {
        stubTrain(new TrainQueryResult(List.of(), TrainQueryResult.Status.NO_RESULTS,
                "该日期没有符合条件的车次", Instant.now()));
        stubDriving(new AmapRoute(100_000, 3_600, List.of(), new BigDecimal("50")));
        when(flightQueryService.query("太原", "北京", DATE, TransportCompareService.FLIGHT_LIMIT))
                .thenReturn(new FlightQueryResult(List.of(), FlightQueryResult.Status.NO_RESULTS,
                        "该日期没有直飞航班", Instant.now()));

        TransportCompareResult result = service()
                .compare(new TransportCompareRequest("太原", "北京", DATE, 1));

        assertEquals("no_results", result.flight().status());
        assertEquals("available", result.driving().status());
        assertEquals(1, result.options().size(), "只有自驾");
    }

    @Test
    @DisplayName("航班不可用：只降级航班，火车与自驾照常")
    void flightUnavailableDegradesOnlyFlight() {
        stubTrain(new TrainQueryResult(List.of(), TrainQueryResult.Status.NO_RESULTS,
                "该日期没有符合条件的车次", Instant.now()));
        stubDriving(new AmapRoute(100_000, 3_600, List.of(), new BigDecimal("50")));
        when(flightQueryService.query("太原", "北京", DATE, TransportCompareService.FLIGHT_LIMIT))
                .thenReturn(new FlightQueryResult(List.of(), FlightQueryResult.Status.UNAVAILABLE,
                        "航班服务额度不足，请充值后重试", Instant.now()));

        TransportCompareResult result = service()
                .compare(new TransportCompareRequest("太原", "北京", DATE, 1));

        assertEquals("unavailable", result.flight().status());
        assertTrue(result.flight().hint().contains("额度不足"), result.flight().hint());
        assertEquals("available", result.driving().status());
        assertEquals(1, result.options().size(), "自驾照常返回");
    }

    private TransportCompareService service() {
        return new TransportCompareService(trainQueryService, flightQueryService, amapDataService,
                cityGeoLocator, new TransportCostCalculator(new TransportProperties()));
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

    private static FlightOption flightOption() {
        return new FlightOption("HU7614", "海南航空股份有限公司", "B738", "上海浦东", "北京首都",
                "07:25", "09:50", "计划", "100.00%", 145);
    }
}