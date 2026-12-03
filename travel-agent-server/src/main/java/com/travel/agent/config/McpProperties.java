package com.travel.agent.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MCP（Model Context Protocol）工具生态配置。
 * 把外部 MCP server 的工具注册进 ToolRegistry（只读），LLM 意图识别可将「查外部数据」路由到 mcp_* 工具。
 * 传输支持 streamable HTTP（url）与 stdio（command，本机子进程，如 npx 启动的高德地图 MCP）。
 *
 * <p>对应 yml 结构（{@code travel.mcp}）：
 * <pre>
 * travel:
 *   mcp:
 *     enabled: ${MCP_ENABLED:false}          # 总开关，默认关闭；关闭时不拉起任何子进程
 *     servers:
 *       - name: amap                          # 命名空间，工具注册为 mcp_amap_&lt;tool&gt;
 *         command: ["npx", "-y", "@amap/amap-maps-mcp-server"]   # stdio；Windows 会自动补 cmd /c
 *         env: { AMAP_MAPS_API_KEY: "${AMAP_MAPS_API_KEY:}" }    # 子进程环境变量，Key 不落仓库
 *         read-only: true                     # 默认 true；写工具会被 ToolRegistry 拒绝
 *         timeout-ms: 20000                   # 单次 JSON-RPC 等待（含握手）
 *       - name: wiki
 *         url: http://localhost:8807/mcp      # 与 command 二选一（配置了 url 就走 HTTP）
 *         enabled: true                       # per-server 开关，默认 true（不写即维持原行为）
 *         headers:                            # 仅 HTTP 传输；托管服务的鉴权在这里注入
 *           Authorization: ${WIKI_TOKEN:}     # 值支持 ${ENV:} 占位；空值不会发出
 * </pre>
 *
 * 所有新字段都有默认值：既有的 {@code travel.mcp.servers} 配置不写 env / timeout-ms 也能照常启动。
 */
@Data
@Component
@ConfigurationProperties(prefix = "travel.mcp")
public class McpProperties {

    /** 默认关闭；开启后启动时逐个接入 servers，失败的服务器只告警不阻断应用 */
    private boolean enabled = false;

    private List<Server> servers = new ArrayList<>();

    @Data
    public static class Server {

        /** 命名空间：注册后的工具名为 mcp_{name}_{tool}；重复的 name 会让后者工具被拒绝注册 */
        private String name;

        /** streamable HTTP 端点（与 command 二选一；非空时优先走 HTTP） */
        private String url;

        /**
         * stdio 启动命令（命令 + 参数数组，避免 {@code npx -y ...} 被错误拆分）。
         * 例：{@code ["npx","-y","@amap/amap-maps-mcp-server"]}；
         * Windows 上若首项是 npx/npm/pnpm/yarn 或 *.cmd/*.bat，启动时会自动补 {@code cmd /c}。
         */
        private List<String> command;

        /** stdio 子进程的环境变量（如高德 Key，建议用 ${ENV:} 占位注入，不落仓库） */
        private Map<String, String> env = new LinkedHashMap<>();

        /**
         * per-server 开关（默认 true：既有配置不写该字段时行为不变）。
         *
         * <p>总开关 {@code travel.mcp.enabled} 仍然优先生效；这个字段只用来单独摘掉某个 server——
         * 典型场景是 yml 里预置了需要 Token 的托管服务（如 12306 镜像），本地只配了高德 Key。
         * 禁用后该 server 不接入、不出现在状态快照里，也不会产生一次必然失败的外部连接。
         */
        private boolean enabled = true;

        /**
         * streamable HTTP 传输的自定义请求头（仅对配置了 {@code url} 的 server 生效，stdio 无此概念）。
         *
         * <p>用于托管型 MCP 服务的鉴权。值支持 {@code ${ENV:}} 占位，Key 不落仓库；空值由传输层丢弃
         * （未配置 Token 时不会发出空的 {@code Authorization}）。
         *
         * <p>协议关键 Header（{@code Content-Type} / {@code Accept} / {@code Mcp-Session-Id}）由传输层
         * 负责，配置里出现会被拒绝而不是静默覆盖——覆盖它们会破坏握手或会话，且极难排查。
         */
        private Map<String, String> headers = new LinkedHashMap<>();

        /** 注册为只读工具（默认 true；架构约定工具层只允许只读，写操作必须走 AgentPlan 确认） */
        private boolean readOnly = true;

        /** 单次请求超时（毫秒），stdio 也用作子进程响应等待与握手等待 */
        private long timeoutMs = 20000;

        /**
         * 允许注册/调用的远端工具白名单（远端原始工具名，不含 {@code mcp_{server}_} 前缀）。
         * 为空表示不限制——既有配置不写该字段时行为不变。
         */
        private List<String> allowTools = new ArrayList<>();

        /**
         * server 级每分钟调用上限（跨 run 的滑动窗口）。0 表示不限。
         * 用于压住高德 {@code 10021} 这类上游 QPS 限流：把配额花在真实请求上。
         */
        private int maxCallsPerMinute = 0;

        /**
         * server 级每日调用上限（按本机时区的自然日重置，不是滚动 24 小时）。0 表示不限。
         *
         * <p>为什么要有第二道闸：分钟配额只能压住突发，回答不了「按次计费的 server 今天已经花了多少」。
         * 按次计费的上游（航班动态、通用搜索）必须同时受分钟与每日两道闸约束，否则一次故障重试
         * 就能在一天内把预算烧穿。
         */
        private int maxCallsPerDay = 0;

        /**
         * 熔断阈值：连续失败达到该值后打开熔断（快速失败，不再白等超时）。0 表示关闭熔断。
         * 冷却结束后放行一次半开探测，成功闭合、失败立即重新打开。
         */
        private int failureThreshold = 0;

        /** 熔断冷却时长（毫秒），仅在 {@code failure-threshold > 0} 时生效 */
        private long cooldownMs = 60000;
    }
}
