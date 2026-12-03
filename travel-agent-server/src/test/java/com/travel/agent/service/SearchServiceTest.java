package com.travel.agent.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.agent.exception.BusinessException;
import com.travel.agent.tool.AgentTool;
import com.travel.agent.tool.RiskLevel;
import com.travel.agent.tool.ToolRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 通用搜索的契约测试：fixture 按 Tavily 真实返回结构合成（2026-12-03 探针），不触网（R6）。
 *
 * <p>重点钉住注入防护的数据层：只保留 http(s) 来源、清理控制字符、截断摘要；
 * 以及可行动的错误映射（Key 无效 / 限流额度）。
 */
class SearchServiceTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TOOL_NAME = "mcp_tavily_tavily_search";

    @Test
    @DisplayName("解析合成返回：标题/URL/摘要，参数带 query 与 max_results")
    void parsesSyntheticPayload() {
        String payload = """
                {"query":"北京天气","results":[
                  {"title":"示例天气页","url":"https://example.com/weather","content":"示例气温 5 度","score":0.9},
                  {"title":"示例攻略","url":"http://example.org/guide","content":"示例穿搭建议","score":0.8}
                ]}""";
        StubTool tool = new StubTool(TOOL_NAME, payload);
        SearchService.SearchResult result = SearchService.withRegistry(new ToolRegistry(List.of(tool)), MAPPER)
                .search("北京天气", 5);

        assertThat(result.status()).isEqualTo(SearchService.Status.AVAILABLE);
        assertThat(result.hits()).hasSize(2);
        assertThat(result.hits().get(0).title()).isEqualTo("示例天气页");
        assertThat(result.hits().get(0).url()).isEqualTo("https://example.com/weather");
        assertThat(result.hits().get(0).content()).contains("5 度");

        Map<String, Object> args = tool.lastArgs.get();
        assertThat(args.get("query")).isEqualTo("北京天气");
        assertThat(args.get("max_results")).isEqualTo(5);
    }

    @Test
    @DisplayName("空 results 是 NO_RESULTS，不是失败")
    void emptyResultsIsNoResults() {
        SearchService.SearchResult result = service(new StubTool(TOOL_NAME, "{\"query\":\"x\",\"results\":[]}"))
                .search("x", 5);

        assertThat(result.status()).isEqualTo(SearchService.Status.NO_RESULTS);
        assertThat(result.hits()).isEmpty();
        assertThat(result.hint()).contains("没有找到");
    }

    @Test
    @DisplayName("非 JSON / 缺 results 数组：UNKNOWN，不伪装成没有结果")
    void malformedPayloadIsUnknown() {
        assertThat(service(new StubTool(TOOL_NAME, "not-json")).search("x", 5).status())
                .isEqualTo(SearchService.Status.UNKNOWN);
        assertThat(service(new StubTool(TOOL_NAME, "{\"answer\":\"x\"}")).search("x", 5).status())
                .isEqualTo(SearchService.Status.UNKNOWN);
    }

    @Test
    @DisplayName("未接入搜索：UNAVAILABLE 且提示指向配置")
    void missingToolIsUnavailable() {
        SearchService.SearchResult result = service(new StubTool("mcp_amap_maps_geo", "{}")).search("x", 5);

        assertThat(result.status()).isEqualTo(SearchService.Status.UNAVAILABLE);
        assertThat(result.hint()).contains("未接入");
    }

    @Test
    @DisplayName("Key 无效与限流：映射为可行动提示，不抛异常打断问答")
    void businessErrorsAreActionable() {
        SearchService.SearchResult invalid = service(new StubTool(TOOL_NAME, "",
                new BusinessException(502, "外部工具 mcp_tavily_tavily_search 暂时不可用：HTTP 401 Unauthorized")))
                .search("x", 5);
        assertThat(invalid.status()).isEqualTo(SearchService.Status.UNAVAILABLE);
        assertThat(invalid.hint()).contains("Key 无效").contains("TAVILY_API_KEY");

        SearchService.SearchResult limited = service(new StubTool(TOOL_NAME, "",
                new BusinessException(502, "HTTP 429 rate limit exceeded")))
                .search("x", 5);
        assertThat(limited.hint()).contains("额度");
    }

    @Test
    @DisplayName("注入防护：非 http(s) 链接被丢弃、控制字符被清理、摘要被截断")
    void sanitizesExternalContent() {
        String longContent = "x".repeat(800);
        String payload = "{\"results\":["
                + "{\"title\":\"无链接结果\",\"url\":\"javascript:alert(1)\",\"content\":\"bad\"},"
                + "{\"title\":\"标题\\u0000注入\",\"url\":\"https://ok.example/a\",\"content\":\"第一行\\r\\n第二行\\u0007" + longContent + "\"}"
                + "]}";
        SearchService.SearchResult result = service(new StubTool(TOOL_NAME, payload)).search("x", 5);

        assertThat(result.hits()).as("无法溯源的条目直接丢弃").hasSize(1);
        SearchService.SearchHit hit = result.hits().get(0);
        assertThat(hit.title()).doesNotContain("\u0000").contains("注入");
        assertThat(hit.content()).contains("第一行\n第二行").doesNotContain("\u0007");
        assertThat(hit.content().length()).as("摘要截断到 500 字 + 省略号").isLessThanOrEqualTo(501);
    }

    @Test
    @DisplayName("结果条数按 limit 截断；city/空 query 不调用上游")
    void respectsLimitAndBlankQuery() {
        String payload = "{\"results\":["
                + "{\"title\":\"a\",\"url\":\"https://a.example\",\"content\":\"a\"},"
                + "{\"title\":\"b\",\"url\":\"https://b.example\",\"content\":\"b\"},"
                + "{\"title\":\"c\",\"url\":\"https://c.example\",\"content\":\"c\"}"
                + "]}";
        StubTool tool = new StubTool(TOOL_NAME, payload);
        assertThat(service(tool).search("x", 2).hits()).hasSize(2);

        StubTool noCall = new StubTool(TOOL_NAME, payload);
        assertThat(service(noCall).search(" ", 5).status()).isEqualTo(SearchService.Status.NO_RESULTS);
        assertThat(noCall.calls.get()).isZero();
    }

    private static SearchService service(AgentTool tool) {
        return SearchService.withRegistry(new ToolRegistry(List.of(tool)), MAPPER);
    }

    private static final class StubTool implements AgentTool {

        private final String name;
        private final String response;
        private final RuntimeException failure;
        private final AtomicInteger calls = new AtomicInteger();
        private final AtomicReference<Map<String, Object>> lastArgs = new AtomicReference<>();

        StubTool(String name, String response) {
            this(name, response, null);
        }

        StubTool(String name, String response, RuntimeException failure) {
            this.name = name;
            this.response = response;
            this.failure = failure;
        }

        @Override
        public String getName() {
            return name;
        }

        @Override
        public String getDescription() {
            return "stub";
        }

        @Override
        public RiskLevel getRiskLevel() {
            return RiskLevel.LOW;
        }

        @Override
        public boolean readOnly() {
            return true;
        }

        @Override
        public Object execute(Map<String, Object> args) {
            calls.incrementAndGet();
            lastArgs.set(args);
            if (failure != null) {
                throw failure;
            }
            return response;
        }
    }
}