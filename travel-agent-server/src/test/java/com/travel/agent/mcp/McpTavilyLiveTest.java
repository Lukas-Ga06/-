package com.travel.agent.mcp;

import com.travel.agent.service.SearchService;
import com.travel.agent.tool.AgentTool;
import com.travel.agent.tool.ToolRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.net.URI;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tavily 通用搜索的**真实调用验收**（人工按需运行，不进 CI）：默认 skipped，不触网（R6）。
 *
 * <p>补的是 {@code SearchServiceTest} 证明不了的那一段：真实 Bearer 鉴权、真实 streamable HTTP、
 * 真实 {@code results[]} 返回 → http(s) 过滤与截断 → {@link SearchService} 三态。
 * Key 只从环境变量读，不回显（R7）。
 *
 * <pre>
 * MCP_IT=true MCP_ENABLED=true MCP_TAVILY_ENABLED=true TAVILY_API_KEY=… \
 *   mvn -B -Dtest=McpTavilyLiveTest -DfailIfNoTests=false test
 * </pre>
 *
 * <p><b>条款约束</b>：Tavily 禁止未经书面同意对外披露其性能/评测读数（latency / errors / evaluation），
 * 因此本类只打印命中条数与来源 host，不把时延或结果内容写入仓库证据；真实样本只留在本机
 * {@code .evidence/}（已 gitignore）。Tavily 允许在自有产品中展示标题 / URL / 摘要（见
 * {@code docs/ACCEPTANCE.md} 条款记录），但原始响应不入库。
 */
@EnabledIfEnvironmentVariable(named = "MCP_IT", matches = "true")
@SpringBootTest
@ActiveProfiles("test")
class McpTavilyLiveTest {

    /** 远端工具 tavily_search 注册后的名字 */
    private static final String TOOL_NAME = "mcp_tavily_tavily_search";

    @Autowired
    private ToolRegistry toolRegistry;

    @Autowired
    private SearchService searchService;

    @Test
    @DisplayName("Tavily 搜索工具已注册且只读")
    void searchToolIsRegisteredAndReadOnly() {
        AgentTool tool = toolRegistry.get(TOOL_NAME);
        assertThat(tool).as("未注册 %s：检查 MCP_ENABLED / MCP_TAVILY_ENABLED / TAVILY_API_KEY", TOOL_NAME)
                .isNotNull();
        assertThat(tool.readOnly()).as("MCP 工具必须只读，注册闸门才放行").isTrue();
    }

    @Test
    @DisplayName("真实搜索：返回可展示的 http(s) 结果，标题与摘要非空")
    void realSearchReturnsDisplayableHits() {
        SearchService.SearchResult result = searchService.search("上海到北京 高铁 最快几小时", 5);

        assertThat(result.status())
                .as("真实搜索状态（hint=%s）", result.hint())
                .isEqualTo(SearchService.Status.AVAILABLE);
        assertThat(result.hits()).as("应命中网页结果").isNotEmpty()
                .hasSizeLessThanOrEqualTo(SearchService.DEFAULT_LIMIT);
        assertThat(result.queriedAt()).isNotNull();

        List<String> hosts = result.hits().stream().map(hit -> {
            assertThat(hit.title()).as("标题").isNotBlank();
            assertThat(hit.content()).as("摘要").isNotBlank();
            URI uri = URI.create(hit.url());
            assertThat(uri.getScheme()).as("来源协议只能是 http(s)：%s", hit.url())
                    .isIn("http", "https");
            return uri.getHost();
        }).toList();

        System.out.printf("[mcp-it] tavily 命中 %d 条，来源 host=%s（按条款不打印时延与正文）%n",
                result.hits().size(), hosts);
    }
}