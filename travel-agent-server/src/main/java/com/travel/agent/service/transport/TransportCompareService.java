package com.travel.agent.service.transport;

import com.travel.agent.exception.BusinessException;
import com.travel.agent.model.AmapRoute;
import com.travel.agent.model.ProviderState;
import com.travel.agent.model.ProviderStatus;
import com.travel.agent.model.TransportCompareResult;
import com.travel.agent.model.TransportOption;
import com.travel.agent.service.AmapDataService;
import com.travel.agent.service.CityGeoLocator;
import com.travel.agent.util.ErrorSummary;
import com.travel.agent.util.GeoUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * 火车、航班与自驾的真实数据对比。
 *
 * <p>三侧各自 fail-fast、互不影响：火车侧走 {@link TrainQueryService}（内部是 MCP 治理链路），
 * 航班侧走 {@link FlightQueryService}（飞常准 MCP，按次计费），自驾侧走高德
 * （MCP 优先、REST 兜底）。任一侧不可用只降级该侧，其余选项照常返回；
 * 三侧都不可用就返回空选项 + 各自 provider 状态，由前端提示稍后重试，不伪造数据。
 *
 * <p>顺序执行而不是并行：三条链路自身都已是「失败即返回」的短路径，先并行化会多引入一个线程池
 * 与不确定性；等实测确认串行会拖垮规划时间预算再改。顺序是火车 → 航班 → 自驾：火车是主选项，
 * 航班查询依赖火车结果做门控（{@link #FLIGHT_DISTANCE_THRESHOLD_KM}），自驾最慢放最后。
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class TransportCompareService {

    /** 一次对比取几趟代表车次：够比较，又不会把前端列表与后续提示词灌满 */
    static final int TRAIN_LIMIT = 5;

    /** 一次对比取几个航班：与火车一致取 5 条 */
    static final int FLIGHT_LIMIT = 5;

    /**
     * 短途门控：两城直线距离不到 800 km 且火车有结果时不查航班。
     *
     * <p>理由是成本与信噪比：短途飞机没有竞争力（加上往返机场与安检更慢），
     * 而航班查询按次计费（¥0.5/次），没有决策价值就不该花这笔钱。
     */
    static final double FLIGHT_DISTANCE_THRESHOLD_KM = 800;

    private final TrainQueryService trainQueryService;
    private final FlightQueryService flightQueryService;
    private final AmapDataService amapDataService;
    private final CityGeoLocator cityGeoLocator;
    private final TransportCostCalculator costCalculator;

    public TransportCompareResult compare(TransportCompareRequest request) {
        if (request == null || isBlank(request.departure()) || isBlank(request.destination())
                || request.travelDate() == null) {
            throw new BusinessException(400, "交通对比需要出发城市、到达城市与出行日期");
        }
        Instant queriedAt = Instant.now();
        List<TransportOption> options = new ArrayList<>();

        TrainQueryResult trainResult = trainQueryService.query(
                request.departure(), request.destination(), request.travelDate(), TRAIN_LIMIT);
        options.addAll(trainOptions(trainResult, request.passengers()));

        FlightOutcome flight = flight(request, trainResult);
        options.addAll(flight.options());

        DrivingOutcome driving = driving(request, queriedAt);
        if (driving.option() != null) {
            options.add(driving.option());
        }

        return new TransportCompareResult(request.departure(), request.destination(),
                request.travelDate(), request.passengers(), options,
                trainStatus(trainResult), driving.status(), flight.status(), queriedAt);
    }

    /**
     * 航班侧：短途且火车有结果 → 不查询（NOT_CALLED，不花钱）；否则真实查询并按五态降级。
     * 城市定位失败时照常查询——不能因为算不出距离就丢掉一个可能有价值的数据源。
     *
     * <p>只在火车有结果时才定位两城：火车没结果时航班是唯一替代方案，省掉两次地理编码调用。
     */
    private FlightOutcome flight(TransportCompareRequest request, TrainQueryResult trainResult) {
        if (trainResult.status() == TrainQueryResult.Status.AVAILABLE) {
            Double distanceKm = cityDistanceKm(request.departure(), request.destination());
            if (distanceKm != null && distanceKm < FLIGHT_DISTANCE_THRESHOLD_KM) {
                return new FlightOutcome(List.of(), ProviderStatus.of("flight", ProviderState.NOT_CALLED,
                        "两城直线距离约 " + Math.round(distanceKm) + " km 且火车有结果，本次不查询航班"));
            }
        }
        FlightQueryResult result = flightQueryService.query(
                request.departure(), request.destination(), request.travelDate(), FLIGHT_LIMIT);
        return new FlightOutcome(flightOptions(result), flightStatus(result));
    }

    /** 两城直线距离（km）；任一城市定位失败返回 null，由调用方决定是否跳过门控 */
    private Double cityDistanceKm(String departure, String destination) {
        double[] from = cityGeoLocator.locateCity(departure);
        double[] to = cityGeoLocator.locateCity(destination);
        if (from == null || to == null) {
            return null;
        }
        return GeoUtils.haversineKm(from[0], from[1], to[0], to[1]);
    }

    /** 自驾侧：数据源检查 → 城市坐标 → 高德路线 → 费用估算；任一步失败只降级自驾 */
    private DrivingOutcome driving(TransportCompareRequest request, Instant queriedAt) {
        if (!amapDataService.routeAvailable()) {
            return unavailableDriving("未配置高德数据源（AMAP_KEY 或高德 MCP），自驾无法计算");
        }
        double[] from = cityGeoLocator.locateCity(request.departure());
        if (from == null) {
            return unavailableDriving("无法定位出发城市「" + request.departure() + "」的坐标");
        }
        double[] to = cityGeoLocator.locateCity(request.destination());
        if (to == null) {
            return unavailableDriving("无法定位到达城市「" + request.destination() + "」的坐标");
        }
        AmapRoute route;
        try {
            route = amapDataService.driving(from[0], from[1], to[0], to[1]);
        } catch (RuntimeException e) {
            log.warn("高德驾车路线调用异常: {}", ErrorSummary.describe(e));
            return unavailableDriving("高德驾车路线调用失败");
        }
        if (route == null) {
            return unavailableDriving("高德未返回可用驾车路线（Key 无效、限流或网络不可用）");
        }

        TransportCostCalculator.DrivingCost cost =
                costCalculator.estimate(route.distanceMeters(), route.tolls());
        int minutes = (int) Math.max(1, Math.round(route.durationSeconds() / 60.0));
        TransportOption option = new TransportOption("driving",
                request.departure() + " → " + request.destination() + " 自驾",
                null, null, null, null, minutes, cost.total(), cost.description(), cost.distanceKm(),
                "amap", true, null, queriedAt);
        return new DrivingOutcome(option, ProviderStatus.of("driving", ProviderState.AVAILABLE, null));
    }

    private List<TransportOption> trainOptions(TrainQueryResult result, int passengers) {
        List<TransportOption> options = new ArrayList<>();
        for (TrainOption train : result.options()) {
            BigDecimal unit = train.secondClassPriceYuan() > 0
                    ? BigDecimal.valueOf(train.secondClassPriceYuan())
                    : null;
            BigDecimal total = unit == null ? null : unit.multiply(BigDecimal.valueOf(passengers));
            options.add(new TransportOption("train", train.trainCode(),
                    train.departureStation(), train.arrivalStation(),
                    train.departureTime(), train.arrivalTime(),
                    train.durationMinutes() > 0 ? train.durationMinutes() : null,
                    total, costDescription(unit, passengers, train.secondClassRemaining()),
                    null, "mcp-train12306", true, null, result.queriedAt()));
        }
        return options;
    }

    private static String costDescription(BigDecimal unit, int passengers, String remaining) {
        if (unit == null) {
            return "票价未知（12306 未返回二等座价格）";
        }
        String base = "二等座 ¥" + unit.toPlainString() + " × " + passengers + " 人";
        return remaining == null || remaining.isBlank() ? base : base + "（余票：" + remaining + "）";
    }

    private List<TransportOption> flightOptions(FlightQueryResult result) {
        List<TransportOption> options = new ArrayList<>();
        for (FlightOption flight : result.options()) {
            options.add(new TransportOption("flight", flight.flightNo(),
                    flight.depAirport(), flight.arrAirport(), flight.departTime(), flight.arriveTime(),
                    flight.durationMinutes() > 0 ? flight.durationMinutes() : null,
                    null, flightCostDescription(flight), null, "mcp-variflight", true, null,
                    result.queriedAt()));
        }
        return options;
    }

    /**
     * 航班费用口径：本阶段不接票价比价，明确写「不含票价、不可预订」，避免前端把 null 当免费。
     * 状态、准点率与机型是真实动态的一部分，一并带出来供决策参考。
     */
    private static String flightCostDescription(FlightOption flight) {
        List<String> parts = new ArrayList<>();
        parts.add("航班动态不含票价，不可预订");
        if (!flight.flightState().isBlank()) {
            parts.add("状态：" + flight.flightState());
        }
        if (!flight.ontimeRate().isBlank()) {
            parts.add("准点率：" + flight.ontimeRate());
        }
        if (!flight.aircraftType().isBlank()) {
            parts.add("机型：" + flight.aircraftType());
        }
        return String.join("；", parts);
    }

    /**
     * 火车侧状态映射。{@code INVALID_REQUEST} 归到 error：服务是好的，是这条查询的参数/城市有问题；
     * {@code UNKNOWN} 同样归 error（拿到的结构看不懂，不能声称可用）。
     */
    private static ProviderStatus trainStatus(TrainQueryResult result) {
        ProviderState state = switch (result.status()) {
            case AVAILABLE -> ProviderState.AVAILABLE;
            case NO_RESULTS -> ProviderState.NO_RESULTS;
            case INVALID_REQUEST, UNKNOWN -> ProviderState.ERROR;
            case UNAVAILABLE -> result.hint() != null && result.hint().contains("未接入")
                    ? ProviderState.NOT_CONFIGURED
                    : ProviderState.UNAVAILABLE;
        };
        return ProviderStatus.of("train", state, result.hint());
    }

    private static DrivingOutcome unavailableDriving(String hint) {
        return new DrivingOutcome(null, ProviderStatus.of("driving", ProviderState.UNAVAILABLE, hint));
    }

    /**
     * 航班侧状态映射，口径与火车一致：{@code INVALID_REQUEST}（城市码/日期不被接受）与
     * {@code UNKNOWN}（结构看不懂）都归 error，不能声称可用。
     */
    private static ProviderStatus flightStatus(FlightQueryResult result) {
        ProviderState state = switch (result.status()) {
            case AVAILABLE -> ProviderState.AVAILABLE;
            case NO_RESULTS -> ProviderState.NO_RESULTS;
            case INVALID_REQUEST, UNKNOWN -> ProviderState.ERROR;
            case UNAVAILABLE -> result.hint() != null && result.hint().contains("未接入")
                    ? ProviderState.NOT_CONFIGURED
                    : ProviderState.UNAVAILABLE;
        };
        return ProviderStatus.of("flight", state, result.hint());
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private record DrivingOutcome(TransportOption option, ProviderStatus status) {
    }

    private record FlightOutcome(List<TransportOption> options, ProviderStatus status) {
    }
}