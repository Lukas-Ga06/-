package com.travel.agent.mcp;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.agent.config.McpProperties;
import com.travel.agent.tool.AgentTool;
import com.travel.agent.tool.RiskLevel;
import com.travel.agent.tool.ToolRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * MCP 桥接：启动时逐个接入 travel.mcp.servers，把每个 server 的工具以 mcp_{server}_{tool}
 * 注册进 ToolRegistry（只读，经 SafetyInterceptor 审计）。单个 server 失败只告警，不影响应用与其余 server。
 *
 * <p>P0-A：同时维护一份线程安全的接入状态快照（{@link McpStatusSnapshot}），供
 * {@code /api/system/status} 如实自报「启用了没有 / 连上了几个 server / 注册了几个工具 / 最近错误」，
 * 运维不必再翻启动日志猜 MCP 是否生效。
 *
 * <p>时间戳：每个 server 另记「最近一次真实验证成功/失败的时间」——接入握手与真实工具调用都算验证。
 * 为什么在连接层记录：治理闸门（{@link McpGovernor}）只维护计数，且被配额/熔断拒绝的调用并没有打到
 * 远端，记成失败会把自己的限流说成「server 坏了」。{@link TimedMcpConnection} 只包住真正发出去的调用。
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class McpToolBridge implements SmartLifecycle {

    /** 单个参数说明截断长度：够模型理解，又不至于把提示词撑爆 */
    private static final int MAX_PARAM_DESC = 30;
    /** 注册名里 server 段的最大长度（4+20+1+39 = 64，等于主流 LLM 函数名上限） */
    static final int MAX_SERVER_NAME = 20;
    /** 注册名里 tool 段的最大长度：要容下 maps_direction_transit_integrated（33 字符） */
    static final int MAX_TOOL_NAME = 39;
    /** 状态快照里的错误摘要截断（避免把整段堆栈带进 status 响应） */
    private static final int MAX_ERROR_LENGTH = 300;

    private final McpProperties properties;
    private final ToolRegistry toolRegistry;
    private final ObjectMapper objectMapper;
    private final List<McpConnection> connections = new CopyOnWriteArrayList<>();
    /** 每个配置 server 的接入结果与治理闸门；status() 每次据此重新组装，计数是活的 */
    private final List<ServerEntry> entries = new CopyOnWriteArrayList<>();
    private volatile boolean running = false;

    /**
     * 一个 MCP server 的接入结果（status 数组里的一行）。
     *
     * <p>第二阶段新增治理字段：{@code calls/failures/rejected} 是 server 级累计计数，
     * {@code circuit} 是熔断状态（closed/open/half_open）；{@code callsThisMinute/maxCallsPerMinute}
     * 与 {@code callsToday/maxCallsPerDay} 是两道配额窗口的「已用/上限」
     * （对应两项同为 null 表示未配置该档配额——不是 0 次调用）。
     * 旧构造器保留，供不关心治理的调用方（测试、未启动快照）继续使用。
     *
     * <p>{@code lastVerifiedAt/lastFailureAt} 是最近一次真实验证（接入握手或真实工具调用）成功/失败的时间：
     * 从未发生为 null，各自独立，不用「有没有时间」推断成败。
     */
    public record McpServerStatus(String name, boolean connected, int toolCount, String lastError,
                                  int calls, int failures, int rejected, String circuit,
                                  Integer callsThisMinute, Integer maxCallsPerMinute,
                                  Integer callsToday, Integer maxCallsPerDay,
                                  OffsetDateTime lastVerifiedAt, OffsetDateTime lastFailureAt) {

        /**
         * 不带配额字段与时间戳的构造器：配额四项与两个时间戳为 null。
         *
         * <p>null 在这里有明确含义——「未配置该档配额」或「调用方不关心配额」，
         * 时间戳的 null 则表示「从未真实验证过」。
         * 它<b>不等于</b> 0：0 表示「本窗口/本日确实一次都没调用」（仅在上限已配置时才是可读的事实）。
         */
        public McpServerStatus(String name, boolean connected, int toolCount, String lastError,
                               int calls, int failures, int rejected, String circuit) {
            this(name, connected, toolCount, lastError, calls, failures, rejected, circuit, null, null);
        }

        /** 只带分钟配额窗口的构造器（日配额与时间戳为 null）：旧调用方与旧测试沿用这一形态 */
        public McpServerStatus(String name, boolean connected, int toolCount, String lastError,
                               int calls, int failures, int rejected, String circuit,
                               Integer callsThisMinute, Integer maxCallsPerMinute) {
            this(name, connected, toolCount, lastError, calls, failures, rejected, circuit,
                    callsThisMinute, maxCallsPerMinute, (Integer) null, (Integer) null);
        }

        /** 只带两道配额窗口的构造器（时间戳为 null）：治理指标快照不关心验证时间 */
        public McpServerStatus(String name, boolean connected, int toolCount, String lastError,
                               int calls, int failures, int rejected, String circuit,
                               Integer callsThisMinute, Integer maxCallsPerMinute,
                               Integer callsToday, Integer maxCallsPerDay) {
            this(name, connected, toolCount, lastError, calls, failures, rejected, circuit,
                    callsThisMinute, maxCallsPerMinute, callsToday, maxCallsPerDay, null, null);
        }

        /** 带时间戳但不带日配额的构造器（日配额为 null）：只关心验证时间的旧调用方沿用 */
        public McpServerStatus(String name, boolean connected, int toolCount, String lastError,
                               int calls, int failures, int rejected, String circuit,
                               Integer callsThisMinute, Integer maxCallsPerMinute,
                               OffsetDateTime lastVerifiedAt, OffsetDateTime lastFailureAt) {
            this(name, connected, toolCount, lastError, calls, failures, rejected, circuit,
                    callsThisMinute, maxCallsPerMinute, null, null, lastVerifiedAt, lastFailureAt);
        }

        public McpServerStatus(String name, boolean connected, int toolCount, String lastError) {
            this(name, connected, toolCount, lastError, 0, 0, 0, McpGovernor.CircuitState.CLOSED.tag());
        }
    }

    /** 内部：接入结果 + 治理闸门 + 真实验证时间戳（不对外暴露） */
    private record ServerEntry(String name, boolean connected, int toolCount, String lastError,
                               McpGovernor governor, McpServerTimes times) { }

    /**
     * 单个 server 的真实验证时间戳（并发调用会写，状态接口随时会读）。
     *
     * <p>两个字段各自是独立写入的 {@code volatile} 引用：状态页只要最新快照，不要求并发调用之间严格线性化，
     * 也不需要锁；不存在「成对字段撕裂」（例如 verified=true 配一个失败时间）这种自相矛盾。
     */
    private static final class McpServerTimes {

        private volatile OffsetDateTime lastVerifiedAt;
        private volatile OffsetDateTime lastFailureAt;

        void recordSuccess() {
            lastVerifiedAt = OffsetDateTime.now();
        }

        void recordFailure() {
            lastFailureAt = OffsetDateTime.now();
        }

        OffsetDateTime lastVerifiedAt() {
            return lastVerifiedAt;
        }

        OffsetDateTime lastFailureAt() {
            return lastFailureAt;
        }
    }

    /**
     * 只记录「真的打到 MCP server 的调用」：被白名单/配额/熔断拒绝的调用在 {@link McpAgentTool} 里
     * 就抛了，不会走到这里，因此自己的治理拒绝不会被误记成 server 失败。
     */
    private static final class TimedMcpConnection extends McpConnection {

        private final McpServerTimes times;

        TimedMcpConnection(McpTransport transport, ObjectMapper objectMapper, McpServerTimes times) {
            super(transport, objectMapper);
            this.times = times;
        }

        @Override
        public String callTool(String toolName, Map<String, Object> args) throws Exception {
            try {
                String result = super.callTool(toolName, args);
                times.recordSuccess();
                return result;
            } catch (Exception e) {
                times.recordFailure();
                throw e;
            }
        }
    }

    /**
     * 接入状态快照（不可变，volatile 引用整体替换）。
     *
     * @param enabled   配置是否启用 MCP
     * @param running   桥接是否已启动（start 完成且未 stop）
     * @param toolCount 已注册的 MCP 工具总数
     * @param servers   每个配置 server 的接入结果
     * @param lastError 最近一次接入失败原因（多个失败取第一个），全部成功为 null
     */
    public record McpStatusSnapshot(boolean enabled, boolean running, int toolCount,
                                    List<McpServerStatus> servers, String lastError) {
    }

    /** 未启动/未启用时的空快照 */
    private static final McpStatusSnapshot NOT_STARTED =
            new McpStatusSnapshot(false, false, 0, List.of(), null);

    private volatile McpStatusSnapshot status = NOT_STARTED;

    @Override
    public void start() {
        if (!properties.isEnabled()) {
            List<McpServerStatus> configured = new ArrayList<>();
            for (McpProperties.Server server : properties.getServers()) {
                if (!server.isEnabled()) {
                    continue;
                }
                configured.add(new McpServerStatus(displayName(server), false, 0, null));
            }
            status = new McpStatusSnapshot(false, false, 0, List.copyOf(configured), null);
            log.info("MCP 未启用 (travel.mcp.enabled=false)，仅使用内置工具");
            return;
        }
        running = true;
        entries.clear();
        for (McpProperties.Server server : properties.getServers()) {
            if (!server.isEnabled()) {
                // 禁用是显式配置，不是失败：不进状态快照，也不产生一次必然失败的外部连接
                log.info("MCP 服务器 [{}] 已按配置禁用（enabled=false），跳过接入", displayName(server));
                continue;
            }
            entries.add(connect(server));
        }
        int totalTools = entries.stream().filter(ServerEntry::connected)
                .mapToInt(ServerEntry::toolCount).sum();
        String lastError = entries.stream()
                .map(ServerEntry::lastError)
                .filter(error -> error != null && !error.isBlank())
                .findFirst()
                .orElse(null);
        status = new McpStatusSnapshot(true, true, totalTools, rows(), lastError);
        log.info("MCP 接入完成：{} 个 server，共 {} 个工具{}", entries.size(), totalTools,
                lastError == null ? "" : "（最近错误：" + lastError + "）");
    }

    private ServerEntry connect(McpProperties.Server server) {
        String name = displayName(server);
        McpServerTimes times = new McpServerTimes();
        McpGovernor governor = new McpGovernor(name, server);
        McpConnection connection = null;
        try {
            boolean http = server.getUrl() != null && !server.getUrl().isBlank();
            if (!http && (server.getCommand() == null || server.getCommand().isEmpty())) {
                // enabled 打开却既没有 url 也没有 command 是配置错误：按该 server 接入失败上报，不静默忽略
                throw new IllegalStateException("未配置 url 或 command，无法接入");
            }
            if (!http && server.getHeaders() != null && !server.getHeaders().isEmpty()) {
                log.warn("MCP 服务器 [{}] 走 stdio 传输，headers 配置无效（只有 HTTP 传输支持自定义 Header）", name);
            }
            McpTransport transport = http
                    ? new HttpMcpTransport(server.getUrl(), server.getTimeoutMs(), server.getHeaders())
                    : new StdioMcpTransport(server.getCommand(), server.getEnv(), server.getTimeoutMs());
            connection = new TimedMcpConnection(transport, objectMapper, times);
            connection.initialize("travel-agent", "0.1.0");
            int registered = 0;
            for (McpConnection.McpToolDef def : connection.listTools()) {
                // 白名单在注册期就过滤：模型看不到未被允许的工具，提示词与工具清单保持一致
                if (!governor.permitsTool(def.name())) {
                    log.info("MCP 工具 [{}] {} 不在 allow-tools 白名单内，跳过注册", name, def.name());
                    continue;
                }
                String registryName = "mcp_" + sanitize(server.getName(), MAX_SERVER_NAME)
                        + "_" + sanitize(def.name(), MAX_TOOL_NAME);
                McpAgentTool delegate = new McpAgentTool(registryName, def.name(),
                        "(MCP:" + server.getName() + ") " + orDefault(def.description(), def.name()) + paramHint(def.inputSchema()),
                        server.isReadOnly(), connection, name, governor);
                // 上游 schema 带示例时包装一层：示例行与内置工具共用 AgentTool.ExampleArgs，
                // 研究循环按 exampleArgs() 统一渲染，不在这里拼第二份格式
                Map<String, Object> example = exampleArgs(def.inputSchema());
                AgentTool tool = AgentTool.ExampleArgs.line(example).isEmpty()
                        ? delegate : new McpToolWithExample(delegate, example);
                if (toolRegistry.register(tool)) {
                    registered++;
                } else {
                    // 重名（另一个 server 或内置工具已占用）：拒绝注册但不影响其余工具与其它 server
                    log.warn("MCP 工具 {} 与已注册工具重名，已跳过（server={}, 远端工具={}）",
                            registryName, server.getName(), def.name());
                }
            }
            connections.add(connection);
            // 握手 + 工具枚举都是一次真实往返：接入成功即记为一次「真实验证成功」
            times.recordSuccess();
            log.info("MCP 服务器 [{}] ({}) 已接入，注册 {} 个工具", server.getName(),
                    connection.serverName(), registered);
            return new ServerEntry(name, true, registered, null, governor, times);
        } catch (Exception e) {
            // 单个 server 失败只告警：不阻断应用启动，也不影响其余 server
            String error = truncateError(e);
            log.warn("MCP 服务器 [{}] 接入失败，已跳过: {}", server.getName(), error);
            times.recordFailure();
            closeQuietly(connection, server.getName());
            return new ServerEntry(name, false, 0, error, governor, times);
        }
    }

    /**
     * 当前接入状态快照（线程安全）：接入结果取自 {@code status}，逐 server 计数每次都从
     * {@link McpGovernor} 现读——否则状态接口在启动后就再也看不到调用/失败/熔断变化。
     */
    public McpStatusSnapshot status() {
        McpStatusSnapshot base = status;
        if (entries.isEmpty()) {
            return base;
        }
        int totalTools = entries.stream().filter(ServerEntry::connected)
                .mapToInt(ServerEntry::toolCount).sum();
        String lastError = entries.stream()
                .map(ServerEntry::lastError)
                .filter(error -> error != null && !error.isBlank())
                .findFirst()
                .orElse(null);
        return new McpStatusSnapshot(base.enabled(), base.running(), totalTools, rows(), lastError);
    }

    /** 逐 server 状态行：分钟与日两道配额未配置时各自两项为 null，不是 0 */
    private List<McpServerStatus> rows() {
        return entries.stream().map(entry -> {
            McpGovernor.Snapshot snapshot = entry.governor().snapshot();
            int minuteQuota = entry.governor().maxCallsPerMinute();
            int dayQuota = entry.governor().maxCallsPerDay();
            return new McpServerStatus(entry.name(), entry.connected(), entry.toolCount(), entry.lastError(),
                    snapshot.calls(), snapshot.failures(), snapshot.rejected(),
                    snapshot.circuit().tag(),
                    minuteQuota > 0 ? snapshot.callsThisMinute() : null,
                    minuteQuota > 0 ? minuteQuota : null,
                    dayQuota > 0 ? snapshot.callsToday() : null,
                    dayQuota > 0 ? dayQuota : null,
                    entry.times().lastVerifiedAt(),
                    entry.times().lastFailureAt());
        }).toList();
    }

    private static String displayName(McpProperties.Server server) {
        return server.getName() == null || server.getName().isBlank() ? "unnamed" : server.getName();
    }

    private static String truncateError(Exception e) {
        String message = e.getMessage() == null || e.getMessage().isBlank()
                ? e.getClass().getSimpleName() : e.getMessage();
        return message.length() > MAX_ERROR_LENGTH ? message.substring(0, MAX_ERROR_LENGTH) + "…" : message;
    }

    /** 握手/枚举中途失败时回收已拉起的 stdio 子进程，避免测试与运行期泄漏进程 */
    private void closeQuietly(McpConnection connection, String serverName) {
        if (connection == null) {
            return;
        }
        try {
            connection.close();
        } catch (Exception e) {
            log.debug("MCP 服务器 [{}] 失败后清理连接异常: {}", serverName, e.getMessage());
        }
    }

    /**
     * 从 inputSchema 提取参数名清单，追加到工具描述里供 LLM 生成参数：
     * 必填项加 {@code *}，并把每个参数的 description（高德包里是中文说明）截断后一并带上，
     * 避免模型只知道参数名却不知道填什么。
     */
    private String paramHint(JsonNode inputSchema) {
        JsonNode properties = inputSchema == null ? null : inputSchema.path("properties");
        if (properties == null || !properties.isObject() || properties.isEmpty()) {
            return "";
        }
        List<String> names = new ArrayList<>();
        properties.fieldNames().forEachRemaining(names::add);
        JsonNode required = inputSchema.path("required");
        List<String> requiredNames = new ArrayList<>();
        if (required.isArray()) {
            required.forEach(n -> requiredNames.add(n.asText()));
        }
        StringBuilder hint = new StringBuilder("（参数: ");
        for (int i = 0; i < names.size(); i++) {
            if (i > 0) {
                hint.append(", ");
            }
            String param = names.get(i);
            hint.append(param).append(requiredNames.contains(param) ? "*" : "");
            String paramDesc = properties.path(param).path("description").asText("");
            if (!paramDesc.isBlank()) {
                paramDesc = sanitizeParamDesc(paramDesc);
                if (paramDesc.length() > MAX_PARAM_DESC) {
                    paramDesc = paramDesc.substring(0, MAX_PARAM_DESC) + "…";
                }
                hint.append('(').append(paramDesc).append(')');
            }
        }
        return hint.append(requiredNames.isEmpty() ? "）" : "；*为必填）").toString();
    }

    /**
     * 从远端 inputSchema 提取示例参数（P0-B）：优先 JSON Schema 标准的 {@code examples[0]}，
     * 其次根级 {@code default}；两者都不是对象（或缺失）就当无示例。
     *
     * <p>这里只做提取，不拼格式：渲染统一走 {@link AgentTool.ExampleArgs#line}，
     * 与内置工具同一份代码，输出格式不会跑偏。
     */
    Map<String, Object> exampleArgs(JsonNode inputSchema) {
        JsonNode first = firstExample(inputSchema);
        if (first == null) {
            return Map.of();
        }
        try {
            Map<String, Object> converted = objectMapper.convertValue(first,
                    new TypeReference<Map<String, Object>>() { });
            return converted == null ? Map.of() : converted;
        } catch (IllegalArgumentException e) {
            // 上游示例结构异常只丢示例，不影响工具注册与调用
            return Map.of();
        }
    }

    /** 示例的取值顺序：{@code examples[0]} → 根级 {@code default}；只接受对象值（args 必须是对象） */
    private static JsonNode firstExample(JsonNode inputSchema) {
        if (inputSchema == null) {
            return null;
        }
        JsonNode examples = inputSchema.path("examples");
        if (examples.isArray() && !examples.isEmpty() && examples.get(0).isObject()) {
            return examples.get(0);
        }
        JsonNode fallback = inputSchema.path("default");
        return fallback.isObject() ? fallback : null;
    }

    /**
     * 参数说明里可能带 {@code , ( ) ；}（高德 {@code maps_distance} 的 type 说明就含逗号和括号），
     * 直接拼进「（参数: a*(说明), b）」会打断这个格式、也会打断下游对必填标记的解析。
     * 因此统一换成全角/等价字符，保证 ASCII 逗号只作参数分隔、全角「；」只作必填段分隔。
     */
    static String sanitizeParamDesc(String raw) {
        return raw.replaceAll("[\\r\\n]+", " ").trim()
                .replace('(', '（')
                .replace(')', '）')
                .replace(',', '，')
                .replace('；', ';');
    }

    /**
     * 规范化名字片段：小写、非 [a-z0-9_] 换成下划线、限制最大长度。
     *
     * <p>长度上限的意义：注册名总长 {@code mcp_ + server + _ + tool} 必须留在 LLM 函数名上限内
     * （主流模型 64 字符）。因此 server 段最多 {@value #MAX_SERVER_NAME}、tool 段最多
     * {@value #MAX_TOOL_NAME}，合计 4+20+1+39=64。tool 段给到 39 是为了保住真实工具名——
     * 高德包的 {@code maps_direction_transit_integrated}（33 字符）若按旧的 20 截断，
     * 会变成 {@code maps_direction_trans}，既丢语义又让适配层无法按真名映射。
     */
    static String sanitize(String raw, int maxLength) {
        String cleaned = (raw == null ? "srv" : raw).toLowerCase()
                .replaceAll("[^a-z0-9_]", "_");
        if (cleaned.isBlank() || cleaned.equals("_")) {
            cleaned = "srv";
        }
        return cleaned.length() > maxLength ? cleaned.substring(0, maxLength) : cleaned;
    }

    private String orDefault(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    @Override
    public void stop() {
        running = false;
        for (McpConnection connection : connections) {
            try {
                connection.close();
            } catch (Exception e) {
                log.warn("MCP 连接关闭失败: {}", e.getMessage());
            }
        }
        connections.clear();
        // 关闭后不再有可用连接：快照保留「启用过」的事实，但报告为未连接；
        // 治理计数保留（停止后仍可解释「这次运行里这个 server 被调了多少次/熔断过没有」）
        List<ServerEntry> stopped = entries.stream()
                .map(entry -> new ServerEntry(entry.name(), false, 0, entry.lastError(),
                        entry.governor(), entry.times()))
                .toList();
        entries.clear();
        entries.addAll(stopped);
        status = new McpStatusSnapshot(status.enabled(), false, 0, rows(), status.lastError());
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    /**
     * 只读包装：把上游示例挂到已注册的 MCP 工具上，让研究循环按 {@link AgentTool#exampleArgs()}
     * 渲染「示例: {...}」。除示例外全部委托——只读闸门、审计与治理仍在 {@link McpAgentTool} 内，
     * 参数校验口径也不变（MCP 工具仍不声明结构化参数，避免误伤上游未声明但可用的字段）。
     */
    private static final class McpToolWithExample implements AgentTool {

        private final McpAgentTool delegate;
        private final Map<String, Object> example;

        McpToolWithExample(McpAgentTool delegate, Map<String, Object> example) {
            this.delegate = delegate;
            this.example = example;
        }

        @Override
        public String getName() {
            return delegate.getName();
        }

        @Override
        public String getDescription() {
            return delegate.getDescription();
        }

        @Override
        public RiskLevel getRiskLevel() {
            return delegate.getRiskLevel();
        }

        @Override
        public boolean readOnly() {
            return delegate.readOnly();
        }

        @Override
        public Map<String, Object> exampleArgs() {
            return example;
        }

        @Override
        public Object execute(Map<String, Object> args) {
            return delegate.execute(args);
        }
    }
}
