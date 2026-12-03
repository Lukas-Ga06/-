package com.travel.agent.service.transport;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.agent.exception.BusinessException;
import com.travel.agent.tool.AgentTool;
import com.travel.agent.tool.ToolRegistry;
import com.travel.agent.util.ErrorSummary;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 飞常准航班动态查询（代码固定路径）。
 *
 * <p>与 12306 同一条链路：{@link ToolRegistry} 里注册的 MCP 工具 → {@link AgentTool#execute}
 * → {@code McpAgentTool} 的配额/熔断闸门。不新建 HTTP 客户端直连，否则配额、熔断与审计全部被绕开。
 *
 * <p>契约来自真实探针（2026-12-03，见 {@code .tools/variflight-probe/}，样本不入仓）：
 * <ul>
 *   <li>返回文本是 Python dict repr，前缀 {@code "Flight search results: "}，不是 JSON——
 *       直接 JSON.parse 会失败，按引号替换会损坏含撇号的值，因此用 {@link PythonLiterals} 严格解析；</li>
 *   <li>有航班时 {@code data} 是数组，字段 FlightNo / FlightCompany / ftype / FlightDepAirport /
 *       FlightArrAirport / FlightDeptimePlanDate / FlightArrtimePlanDate / FlightState / OntimeRate；</li>
 *   <li>无结果时调用本身成功（isError=false），{@code data} 变成
 *       {@code {'error_code': 10, 'error': '暂无数据'}}——把它当故障会误触发熔断；</li>
 *   <li>参数校验失败与 401/403 都是 isError=true 的文本（{@code "Error executing tool ..."}），
 *       由 {@code McpAgentTool} 包成 502 BusinessException，这里按文本区分原因。</li>
 * </ul>
 *
 * <p>只查询不预订：航班数据只作决策参考，不含票价与库存，也不提供下单入口。
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class FlightQueryService {

    /** 远端工具 searchFlightsByDepArr 注册后的后缀：sanitize 会把驼峰压成小写、无下划线 */
    private static final String FLIGHTS_TOOL_SUFFIX = "_searchflightsbydeparr";
    /** 服务端把业务数据包在 Python repr 文本里，前缀固定 */
    private static final String RESULT_PREFIX = "Flight search results:";
    /** 无结果的业务码：成功调用 + error_code=10，不是故障 */
    private static final int NO_DATA_CODE = 10;
    /** 一次对比取几个航班：与火车一致取 5 条，够比较又不灌满提示词 */
    static final int DEFAULT_LIMIT = 5;
    private static final DateTimeFormatter PLAN_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** 中文城市名 → IATA 城市码（三字码）。只覆盖有直飞查询需求的主要城市，未命中不猜测。 */
    private static final Map<String, String> CITY_CODES = Map.ofEntries(
            Map.entry("北京", "BJS"), Map.entry("上海", "SHA"), Map.entry("广州", "CAN"),
            Map.entry("深圳", "SZX"), Map.entry("成都", "CTU"), Map.entry("杭州", "HGH"),
            Map.entry("西安", "XIY"), Map.entry("重庆", "CKG"), Map.entry("南京", "NKG"),
            Map.entry("武汉", "WUH"), Map.entry("长沙", "CSX"), Map.entry("昆明", "KMG"),
            Map.entry("青岛", "TAO"), Map.entry("厦门", "XMN"), Map.entry("天津", "TSN"),
            Map.entry("郑州", "CGO"), Map.entry("济南", "TNA"), Map.entry("大连", "DLC"),
            Map.entry("沈阳", "SHE"), Map.entry("哈尔滨", "HRB"), Map.entry("福州", "FOC"),
            Map.entry("南宁", "NNG"), Map.entry("海口", "HAK"), Map.entry("三亚", "SYX"),
            Map.entry("贵阳", "KWE"), Map.entry("兰州", "LHW"), Map.entry("银川", "INC"),
            Map.entry("西宁", "XNN"), Map.entry("乌鲁木齐", "URC"), Map.entry("呼和浩特", "HET"),
            Map.entry("太原", "TYN"), Map.entry("石家庄", "SJW"), Map.entry("合肥", "HFE"),
            Map.entry("南昌", "KHN"), Map.entry("宁波", "NGB"), Map.entry("温州", "WNZ"),
            Map.entry("珠海", "ZUH"), Map.entry("无锡", "WUX"), Map.entry("桂林", "KWL"),
            Map.entry("拉萨", "LXA"), Map.entry("丽江", "LJG"), Map.entry("西双版纳", "JHG"),
            Map.entry("敦煌", "DNH"), Map.entry("张家界", "DYG"), Map.entry("大理", "DLU"),
            Map.entry("泉州", "JJN"), Map.entry("烟台", "YNT"), Map.entry("威海", "WEH"),
            Map.entry("汕头", "SWA"), Map.entry("喀什", "KHG"), Map.entry("延吉", "YNJ"),
            Map.entry("包头", "BAV"), Map.entry("鄂尔多斯", "DSN"), Map.entry("榆林", "UYN"));

    private final ToolRegistry toolRegistry;
    private final ObjectMapper objectMapper;

    /**
     * 查询某天两城之间的直飞航班。
     *
     * <p>失败即降级、不重试：配额/熔断拒绝（503）与远端异常都直接映射为不可用，
     * 把时间预算留给火车/自驾，或明确告诉用户稍后再试。
     */
    public FlightQueryResult query(String departureCity, String destinationCity, LocalDate travelDate, int limit) {
        if (isBlank(departureCity) || isBlank(destinationCity) || travelDate == null) {
            return FlightQueryResult.invalidRequest("出发城市、到达城市与出行日期都不能为空");
        }
        String depCityCode = cityCode(departureCity);
        String arrCityCode = cityCode(destinationCity);
        if (depCityCode == null || arrCityCode == null) {
            return FlightQueryResult.invalidRequest("航班查询暂不支持该城市（缺少 IATA 城市码）："
                    + (depCityCode == null ? departureCity : destinationCity));
        }
        AgentTool tool = findFlightsTool();
        if (tool == null) {
            return FlightQueryResult.unavailable("航班服务未接入（MCP 未启用或 variflight 连接失败）");
        }

        Map<String, Object> args = new LinkedHashMap<>();
        args.put("date", travelDate.toString());
        args.put("depcity", depCityCode);
        args.put("arrcity", arrCityCode);
        args.put("limit", limit > 0 ? limit : DEFAULT_LIMIT);
        // 只要核心字段：前端只展示航班号/机场/时刻/状态，不需要值机柜台与机型细节
        args.put("detail", "summary");

        Object raw;
        try {
            raw = tool.execute(args);
        } catch (BusinessException e) {
            return fromBusinessError(e.getMessage());
        } catch (RuntimeException e) {
            log.warn("航班动态查询异常: {}", ErrorSummary.describe(e));
            return FlightQueryResult.unknown("航班动态查询失败（" + e.getClass().getSimpleName() + "）");
        }
        return parse(raw, limit);
    }

    /**
     * 治理拒绝与远端业务错误都走 BusinessException(502)；按文本区分原因，给出可行动的提示。
     * 401/403 是飞常准的 Key/余额语义，与「服务挂了」不同：换 Key 或充值后自会恢复。
     */
    private static FlightQueryResult fromBusinessError(String message) {
        String reason = message == null ? "" : message;
        String lower = reason.toLowerCase(Locale.ROOT);
        if (lower.contains("401") || lower.contains("invalid api key")) {
            return FlightQueryResult.unavailable("航班服务 Key 无效或缺失（VARIFLIGHT_API_KEY）");
        }
        if (lower.contains("403") || lower.contains("balance") || reason.contains("余额")) {
            return FlightQueryResult.unavailable("航班服务额度不足，请充值后重试");
        }
        if (lower.contains("validation error") || lower.contains("field required")) {
            return FlightQueryResult.invalidRequest("航班查询参数不合法（城市码或日期格式不被接受）");
        }
        return FlightQueryResult.unavailable(reason.isBlank() ? "航班服务暂时不可用" : reason);
    }

    /** 在已注册工具里按后缀查找：server 别名不同也能命中 */
    private AgentTool findFlightsTool() {
        for (AgentTool tool : toolRegistry.all().values()) {
            String name = tool.getName();
            if (name.startsWith("mcp_") && name.endsWith(FLIGHTS_TOOL_SUFFIX)) {
                return tool;
            }
        }
        return null;
    }

    private FlightQueryResult parse(Object raw, int limit) {
        String text = raw instanceof String value ? value.trim() : "";
        if (text.isEmpty()) {
            return FlightQueryResult.noResults("飞常准没有返回航班数据");
        }
        String payload = text.startsWith(RESULT_PREFIX)
                ? text.substring(RESULT_PREFIX.length()).trim() : text;
        JsonNode root;
        try {
            root = PythonLiterals.parse(payload, objectMapper);
        } catch (IllegalArgumentException e) {
            log.warn("飞常准返回无法解析: {}", abbreviate(text));
            return FlightQueryResult.unknown("航班数据格式无法识别");
        }
        if (root.path("code").asInt(0) != 200) {
            log.warn("飞常准返回非 200: code={} message={}",
                    root.path("code").asInt(-1), root.path("message").asText(""));
            return FlightQueryResult.unknown("航班服务返回异常（code=" + root.path("code").asInt(-1) + "）");
        }
        JsonNode data = root.path("data");
        if (data.isObject()) {
            // 无结果是成功调用 + data.error_code=10；其它业务错误归 UNKNOWN，不伪装成「没有航班」
            int errorCode = data.path("error_code").asInt(0);
            String error = data.path("error").asText("");
            if (errorCode == NO_DATA_CODE) {
                return FlightQueryResult.noResults(error.isBlank() ? "该日期没有直飞航班" : error);
            }
            log.warn("飞常准业务错误: error_code={} error={}", errorCode, error);
            return FlightQueryResult.unknown("航班服务业务错误（" + error + "）");
        }
        if (!data.isArray()) {
            return FlightQueryResult.unknown("航班返回结构异常（data 既不是航班数组也不是错误对象）");
        }
        int max = limit > 0 ? limit : DEFAULT_LIMIT;
        List<FlightOption> options = new ArrayList<>();
        for (JsonNode node : data) {
            if (options.size() >= max) {
                break;
            }
            FlightOption option = toOption(node);
            if (option != null) {
                options.add(option);
            }
        }
        if (options.isEmpty()) {
            return FlightQueryResult.noResults("该日期没有直飞航班");
        }
        options.sort(Comparator.comparing(FlightOption::departTime));
        return new FlightQueryResult(options, FlightQueryResult.Status.AVAILABLE, null, Instant.now());
    }

    /** 缺航班号/机场/时刻的记录无法展示也无法比较：跳过而不是编一条空航班 */
    private FlightOption toOption(JsonNode node) {
        String flightNo = text(node, "FlightNo");
        String depAirport = text(node, "FlightDepAirport");
        String arrAirport = text(node, "FlightArrAirport");
        String depPlan = text(node, "FlightDeptimePlanDate");
        String arrPlan = text(node, "FlightArrtimePlanDate");
        if (flightNo.isEmpty() || depAirport.isEmpty() || arrAirport.isEmpty()
                || depPlan.isEmpty() || arrPlan.isEmpty()) {
            return null;
        }
        return new FlightOption(flightNo, text(node, "FlightCompany"), text(node, "ftype"),
                depAirport, arrAirport, clock(depPlan), clock(arrPlan),
                text(node, "FlightState"), text(node, "OntimeRate"), durationMinutes(depPlan, arrPlan));
    }

    /** "2026-12-04 07:25:00" → "07:25"；格式不符时原样返回，不猜 */
    static String clock(String planDate) {
        return planDate != null && planDate.length() >= 16 ? planDate.substring(11, 16) : "";
    }

    /** 计划到达 - 计划起飞（分钟）；任一时刻无法解析返回 0，不编造时长 */
    static int durationMinutes(String depPlan, String arrPlan) {
        try {
            LocalDateTime dep = LocalDateTime.parse(depPlan, PLAN_TIME);
            LocalDateTime arr = LocalDateTime.parse(arrPlan, PLAN_TIME);
            long minutes = Duration.between(dep, arr).toMinutes();
            return minutes > 0 ? (int) minutes : 0;
        } catch (DateTimeParseException e) {
            return 0;
        }
    }

    /** 城市名 → IATA 城市码；去掉「市」后缀再匹配，未收录的城市返回 null（不发起一次必然失败的调用） */
    static String cityCode(String city) {
        if (city == null) {
            return null;
        }
        String name = city.trim();
        if (name.endsWith("市")) {
            name = name.substring(0, name.length() - 1);
        }
        return CITY_CODES.get(name);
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