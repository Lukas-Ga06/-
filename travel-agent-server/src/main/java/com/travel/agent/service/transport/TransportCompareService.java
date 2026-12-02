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
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * 火车与自驾的真实数据对比。
 *
 * <p>两侧各自 fail-fast、互不影响：火车侧走 {@link TrainQueryService}（内部是 MCP 治理链路），
 * 自驾侧走高德（MCP 优先、REST 兜底）。任一侧不可用只降级该侧，另一侧的选项照常返回；
 * 两侧都不可用就返回空选项 + 两个 provider 状态，由前端提示稍后重试，不伪造数据。
 *
 * <p>顺序执行而不是并行：两条链路自身都已是「失败即返回」的短路径，先并行化会多引入一个线程池
 * 与不确定性；等实测确认串行会拖垮规划时间预算再改。当前顺序是火车在前——它是主选项。
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class TransportCompareService {

    /** 一次对比取几趟代表车次：够比较，又不会把前端列表与后续提示词灌满 */
    static final int TRAIN_LIMIT = 5;

    private final TrainQueryService trainQueryService;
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

        DrivingOutcome driving = driving(request, queriedAt);
        if (driving.option() != null) {
            options.add(driving.option());
        }

        return new TransportCompareResult(request.departure(), request.destination(),
                request.travelDate(), request.passengers(), options,
                trainStatus(trainResult), driving.status(), queriedAt);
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

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private record DrivingOutcome(TransportOption option, ProviderStatus status) {
    }
}