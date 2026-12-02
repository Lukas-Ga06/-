package com.travel.agent.service.transport;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.agent.exception.BusinessException;
import com.travel.agent.tool.AgentTool;
import com.travel.agent.tool.ToolRegistry;
import com.travel.agent.util.ErrorSummary;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 12306 车次查询（代码固定路径）。
 *
 * <p>走的是与模型自主调用完全相同的一条链路：{@link ToolRegistry} 里注册的 MCP 工具 →
 * {@link AgentTool#execute} → {@code McpAgentTool} 内的限流/熔断闸门。不新建 HTTP 客户端直连 12306，
 * 否则配额、熔断、审计与只读校验全部被绕开。
 *
 * <p>契约来自真实探针（见 {@code src/test/resources/mcp/train12306/}）：
 * <ul>
 *   <li>城市中文名可以直接作为 {@code fromStation/toStation}（服务端会展开同城多站），不必先查站码；</li>
 *   <li>{@code format=json} 时返回的是一段 <b>JSON 数组文本</b>，字段含 start_train_code / from_station /
 *       to_station / start_time / arrive_time / lishi / prices[]；</li>
 *   <li>城市识别失败时调用本身是成功的，错误以 {@code "Error: ..."} 文本返回——不识别它就会去 JSON.parse。</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class TrainQueryService {

    /** 远端工具名 get-tickets；桥接层注册时把非 [a-z0-9_] 字符换成下划线，因此这里是下划线形式 */
    private static final String TICKETS_TOOL_SUFFIX = "_get_tickets";
    /** 服务端把业务错误放在成功调用的文本里，前缀固定 */
    private static final String ERROR_PREFIX = "Error:";
    /** 未指定条数时的上限：一次规划只需要几条代表车次，别把整页车次灌进提示词 */
    static final int DEFAULT_LIMIT = 10;
    private static final String SECOND_CLASS_SHORT = "ze";

    private final ToolRegistry toolRegistry;
    private final ObjectMapper objectMapper;

    /**
     * 查询某天两城之间的直达车次。
     *
     * <p>失败即降级，不重试：限流/熔断拒绝（503）与远端异常都直接映射为 {@code UNAVAILABLE}，
     * 把时间预算留给自驾侧或直接告诉用户稍后再试。
     */
    public TrainQueryResult query(String departureCity, String destinationCity, LocalDate travelDate, int limit) {
        if (isBlank(departureCity) || isBlank(destinationCity) || travelDate == null) {
            return TrainQueryResult.invalidRequest("出发城市、到达城市与乘车日期都不能为空");
        }
        AgentTool tool = findTicketsTool();
        if (tool == null) {
            return TrainQueryResult.unavailable("12306 车次服务未接入（MCP 未启用或 server 连接失败）");
        }

        Map<String, Object> args = new LinkedHashMap<>();
        args.put("date", travelDate.toString());
        args.put("fromStation", departureCity.trim());
        args.put("toStation", destinationCity.trim());
        // 文本表格无法可靠解析，csv 还要自己拆列；json 是服务端显式支持的格式
        args.put("format", "json");
        args.put("limitedNum", limit > 0 ? limit : DEFAULT_LIMIT);

        Object raw;
        try {
            raw = tool.execute(args);
        } catch (BusinessException e) {
            // 治理闸门拒绝（403 白名单 / 503 限流熔断）与远端失败同口径：快速降级，不排队
            log.info("12306 车次查询不可用: code={} reason={}", e.getCode(), e.getMessage());
            return TrainQueryResult.unavailable(e.getMessage());
        } catch (RuntimeException e) {
            log.warn("12306 车次查询异常: {}", ErrorSummary.describe(e));
            return TrainQueryResult.unknown("车次查询失败（" + e.getClass().getSimpleName() + "）");
        }
        return parse(raw);
    }

    /** 在已注册工具里按后缀查找：server 命名的别名不同（train12306/train）也能命中 */
    private AgentTool findTicketsTool() {
        for (AgentTool tool : toolRegistry.all().values()) {
            String name = tool.getName();
            if (name.startsWith("mcp_") && name.endsWith(TICKETS_TOOL_SUFFIX)) {
                return tool;
            }
        }
        return null;
    }

    private TrainQueryResult parse(Object raw) {
        String text = raw instanceof String value ? value.trim() : "";
        if (text.isEmpty()) {
            return TrainQueryResult.noResults("12306 没有返回车次");
        }
        if (text.startsWith(ERROR_PREFIX)) {
            String reason = text.substring(ERROR_PREFIX.length()).trim();
            return TrainQueryResult.invalidRequest("12306 无法识别出发/到达车站：" + reason);
        }
        try {
            JsonNode root = objectMapper.readTree(text);
            if (!root.isArray()) {
                log.warn("12306 返回结构不是车次数组: {}", abbreviate(text));
                return TrainQueryResult.unknown("12306 返回结构异常（不是车次数组）");
            }
            List<TrainOption> options = new ArrayList<>();
            for (JsonNode node : root) {
                TrainOption option = toOption(node);
                if (option != null) {
                    options.add(option);
                }
            }
            if (options.isEmpty()) {
                return TrainQueryResult.noResults("该日期没有符合条件的车次");
            }
            // 同发车时间的两条（同车不同到达站）按到达时间排，展示顺序才符合"先到先得"的直觉
            options.sort(Comparator.comparing(TrainOption::departureTime)
                    .thenComparing(TrainOption::arrivalTime));
            return new TrainQueryResult(options, TrainQueryResult.Status.AVAILABLE, null, Instant.now());
        } catch (JsonProcessingException e) {
            log.warn("12306 返回无法解析为 JSON: {}", abbreviate(text));
            return TrainQueryResult.unknown("12306 返回内容无法解析");
        }
    }

    private TrainOption toOption(JsonNode node) {
        String trainCode = text(node, "start_train_code");
        String from = text(node, "from_station");
        String to = text(node, "to_station");
        String depart = text(node, "start_time");
        if (trainCode.isEmpty() || from.isEmpty() || to.isEmpty() || depart.isEmpty()) {
            // 缺关键字段的记录无法展示也无法计价：跳过而不是编一个空车次
            return null;
        }
        String arrive = text(node, "arrive_time");
        String duration = text(node, "lishi");
        List<TrainSeat> seats = new ArrayList<>();
        for (JsonNode seat : node.path("prices")) {
            seats.add(new TrainSeat(text(seat, "seat_name"), text(seat, "short"),
                    seat.path("price").asInt(0), text(seat, "num")));
        }
        TrainSeat secondClass = seats.stream()
                .filter(seat -> SECOND_CLASS_SHORT.equals(seat.shortName()))
                .findFirst()
                .orElse(null);
        int price = secondClass != null && secondClass.priceYuan() > 0
                ? secondClass.priceYuan()
                : seats.stream().mapToInt(TrainSeat::priceYuan).filter(value -> value > 0).min().orElse(0);
        return new TrainOption(trainCode, from, to, depart, arrive, duration,
                parseDurationMinutes(duration), price,
                secondClass == null ? "" : secondClass.remaining(), seats);
    }

    /** "03:47" → 227；无法识别返回 0（排序仍可用发车时间，不编造时长） */
    static int parseDurationMinutes(String duration) {
        if (duration == null || duration.isBlank()) {
            return 0;
        }
        String[] parts = duration.split(":");
        if (parts.length != 2) {
            return 0;
        }
        try {
            return Integer.parseInt(parts[0].trim()) * 60 + Integer.parseInt(parts[1].trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isMissingNode() || value.isNull() ? "" : value.asText("").trim();
    }

    private static String abbreviate(String text) {
        return text.length() > 200 ? text.substring(0, 200) + "…" : text;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}