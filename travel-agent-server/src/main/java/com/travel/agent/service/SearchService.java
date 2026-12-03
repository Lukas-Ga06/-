package com.travel.agent.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.agent.exception.BusinessException;
import com.travel.agent.tool.AgentTool;
import com.travel.agent.tool.ToolRegistry;
import com.travel.agent.util.ErrorSummary;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 通用搜索（Tavily MCP，代码固定路径）：只作问答的参考证据，不直接当事实。
 *
 * <p>走 {@link ToolRegistry} 里注册的 MCP 工具，与 12306 / 航班同形态：
 * 配额、熔断、审计与只读校验都在 {@code McpAgentTool} 内，不新建 HTTP 客户端直连。
 *
 * <p>真实契约（2026-12-03 探针）：工具名 {@code tavily_search}，返回标准 JSON
 * {@code {"results":[{"title","url","content","score",...}]}}；无结果时 results 为空数组。
 *
 * <p><b>注入防护在数据层做三件事</b>：只保留 http(s) 来源、去掉控制字符、
 * 把标题/摘要截断到可审计的长度。提示词层的隔离与「不可信」声明由调用方
 * （{@code RagService}）负责——两层都做，是因为外部文本既是模型输入也是前端展示内容。
 */
@Service
@Slf4j
public class SearchService {

    /** 远端工具 tavily_search 注册后的后缀：sanitize 只保留 [a-z0-9_]，名字不变 */
    private static final String SEARCH_TOOL_SUFFIX = "_tavily_search";
    /** 一次问答最多用几条网页结果：够回答，又不会把提示词灌满 */
    public static final int DEFAULT_LIMIT = 5;
    private static final int MAX_TITLE = 120;
    private static final int MAX_CONTENT = 500;

    /**
     * 延迟取注册表：ToolRegistry → QueryTravelKnowledgeTool → RagService → 本类 → ToolRegistry
     * 会构成构造期循环，用 ObjectProvider 把解析推迟到调用时（与指标组件同一做法）。
     */
    private final ObjectProvider<ToolRegistry> toolRegistry;
    private final ObjectMapper objectMapper;

    public SearchService(ObjectProvider<ToolRegistry> toolRegistry, ObjectMapper objectMapper) {
        this.toolRegistry = toolRegistry;
        this.objectMapper = objectMapper;
    }

    /** 单测直达入口：不经过 Spring，仍按同一套查找逻辑工作 */
    static SearchService withRegistry(ToolRegistry registry, ObjectMapper mapper) {
        return new SearchService(new ObjectProvider<>() {
            @Override
            public ToolRegistry getObject() {
                return registry;
            }
        }, mapper);
    }

    public enum Status {
        AVAILABLE,
        NO_RESULTS,
        UNAVAILABLE,
        UNKNOWN
    }

    /** 一条网页结果；content 已截断、控制字符已清理，可直接进提示词与前端 */
    public record SearchHit(String title, String url, String content) {
    }

    public record SearchResult(List<SearchHit> hits, Status status, String hint, Instant queriedAt) {

        public SearchResult {
            hits = hits == null ? List.of() : List.copyOf(hits);
        }
    }

    /**
     * 搜索一次。失败即降级、不重试：问答可以没有联网证据，但不能因此把回答打成失败。
     */
    public SearchResult search(String query, int limit) {
        if (query == null || query.isBlank()) {
            return new SearchResult(List.of(), Status.NO_RESULTS, "搜索关键词为空", Instant.now());
        }
        AgentTool tool = findSearchTool();
        if (tool == null) {
            return new SearchResult(List.of(), Status.UNAVAILABLE,
                    "搜索服务未接入（MCP 未启用或 tavily 连接失败）", Instant.now());
        }
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("query", query.trim());
        args.put("max_results", limit > 0 ? limit : DEFAULT_LIMIT);

        Object raw;
        try {
            raw = tool.execute(args);
        } catch (BusinessException e) {
            return fromBusinessError(e.getMessage());
        } catch (RuntimeException e) {
            log.warn("通用搜索异常: {}", ErrorSummary.describe(e));
            return new SearchResult(List.of(), Status.UNKNOWN,
                    "搜索失败（" + e.getClass().getSimpleName() + "）", Instant.now());
        }
        return parse(raw, limit);
    }

    /** 治理拒绝与远端错误都走 BusinessException(502)：按文本区分可行动原因 */
    private static SearchResult fromBusinessError(String message) {
        String reason = message == null ? "" : message;
        String lower = reason.toLowerCase(Locale.ROOT);
        if (lower.contains("401") || lower.contains("unauthorized") || lower.contains("api key")) {
            return new SearchResult(List.of(), Status.UNAVAILABLE, "搜索服务 Key 无效或缺失（TAVILY_API_KEY）",
                    Instant.now());
        }
        if (lower.contains("429") || lower.contains("rate limit") || lower.contains("quota")) {
            return new SearchResult(List.of(), Status.UNAVAILABLE, "搜索额度已用尽或被限流，请稍后再试", Instant.now());
        }
        return new SearchResult(List.of(), Status.UNAVAILABLE,
                reason.isBlank() ? "搜索服务暂时不可用" : reason, Instant.now());
    }

    private AgentTool findSearchTool() {
        ToolRegistry registry = toolRegistry.getIfAvailable();
        if (registry == null) {
            return null;
        }
        for (AgentTool tool : registry.all().values()) {
            String name = tool.getName();
            if (name.startsWith("mcp_") && name.endsWith(SEARCH_TOOL_SUFFIX)) {
                return tool;
            }
        }
        return null;
    }

    private SearchResult parse(Object raw, int limit) {
        String text = raw instanceof String value ? value.trim() : "";
        if (text.isEmpty()) {
            return new SearchResult(List.of(), Status.NO_RESULTS, "搜索没有返回结果", Instant.now());
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(text);
        } catch (Exception e) {
            log.warn("搜索返回无法解析: {}", text.length() > 200 ? text.substring(0, 200) + "…" : text);
            return new SearchResult(List.of(), Status.UNKNOWN, "搜索返回格式无法识别", Instant.now());
        }
        JsonNode results = root.path("results");
        if (!results.isArray()) {
            return new SearchResult(List.of(), Status.UNKNOWN, "搜索返回结构异常（缺少 results 数组）", Instant.now());
        }
        int max = limit > 0 ? limit : DEFAULT_LIMIT;
        List<SearchHit> hits = new ArrayList<>();
        for (JsonNode node : results) {
            if (hits.size() >= max) {
                break;
            }
            SearchHit hit = toHit(node);
            if (hit != null) {
                hits.add(hit);
            }
        }
        if (hits.isEmpty()) {
            return new SearchResult(List.of(), Status.NO_RESULTS, "没有找到相关网页", Instant.now());
        }
        return new SearchResult(hits, Status.AVAILABLE, null, Instant.now());
    }

    /** 只保留可展示、可引用的结果：没有 http(s) 链接的条目直接丢弃（无法溯源） */
    private SearchHit toHit(JsonNode node) {
        String url = clean(text(node, "url"), 300);
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            return null;
        }
        String title = clean(text(node, "title"), MAX_TITLE);
        String content = clean(text(node, "content"), MAX_CONTENT);
        if (title.isEmpty() && content.isEmpty()) {
            return null;
        }
        return new SearchHit(title, url, content);
    }

    /** 外部文本去控制字符并截断：换行保留（可读），其它控制字符一律去掉 */
    static String clean(String value, int maxLength) {
        if (value == null) {
            return "";
        }
        String cleaned = value.replace("\r\n", "\n").replace('\r', '\n')
                .replaceAll("[\\p{Cntrl}&&[^\\n\\t]]", "")
                .trim();
        return cleaned.length() > maxLength ? cleaned.substring(0, maxLength) + "…" : cleaned;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isMissingNode() || value.isNull() ? "" : value.asText("").trim();
    }
}