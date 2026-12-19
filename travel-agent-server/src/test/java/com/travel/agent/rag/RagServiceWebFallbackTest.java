package com.travel.agent.rag;

import com.travel.agent.entity.RagChunk;
import com.travel.agent.entity.RagDocument;
import com.travel.agent.llm.LlmClient;
import com.travel.agent.service.SearchService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 问答的联网兜底（阶段 3）：只在知识库没有可靠命中时用公开网页作参考证据。
 *
 * <p>锁住四件事：有知识库依据时不花搜索配额；搜索不可用不把问答打成失败；
 * 规则降级也必须带来源 URL；无结果与「没查」分开说。
 */
class RagServiceWebFallbackTest {

    private final EmbeddingService embedding = mock(EmbeddingService.class);
    private final VectorStore store = mock(VectorStore.class);
    private final LlmClient llm = mock(LlmClient.class);
    private final RagVersionService versionService = mock(RagVersionService.class);
    private final SearchService searchService = mock(SearchService.class);

    private RagService service(double score) {
        when(embedding.embedQuery(any())).thenReturn(new float[]{1.0f, 0.0f});
        RagDocument document = RagDocument.builder().id(1L).title("无关文档").source("内置知识库").build();
        RagChunk chunk = RagChunk.builder().id(2L).documentId(1L).versionId(null).content("与问题无关的片段").build();
        when(store.search(any(), any(), any(), anyInt()))
                .thenReturn(List.of(new VectorSearchResult(chunk, document, score)));
        when(llm.available()).thenReturn(false);
        when(llm.chat(any(), org.mockito.ArgumentMatchers.anyDouble())).thenReturn("LLM 回答");
        RagService ragService = new RagService(embedding, store, llm, versionService);
        ReflectionTestUtils.setField(ragService, "minScore", 0.05);
        ReflectionTestUtils.setField(ragService, "searchService", searchService);
        return ragService;
    }

    private static SearchService.SearchResult webHits() {
        return new SearchService.SearchResult(List.of(
                new SearchService.SearchHit("示例天气页", "https://example.com/weather", "示例气温 5 度")),
                SearchService.Status.AVAILABLE, null, Instant.now());
    }

    @Test
    @DisplayName("知识库无可靠命中：用网页作参考证据，规则降级也带来源与时效声明")
    void fallsBackToWebWhenKnowledgeBaseMisses() {
        when(searchService.search(anyString(), anyInt())).thenReturn(webHits());

        RagService.RagAnswer answer = service(0.01).answer("北京十二月穿什么", null, null);

        assertThat(answer.message()).contains("公开网页").contains("可能过时");
        assertThat(answer.message()).contains("示例天气页").contains("https://example.com/weather");
        assertThat(answer.sources()).singleElement().asString().contains("网页参考");
        assertThat(answer.citations()).isEmpty();
    }

    @Test
    @DisplayName("知识库有可靠命中：不调用搜索（不花配额，内部资料优先）")
    void doesNotSearchWhenKnowledgeBaseHits() {
        RagService.RagAnswer answer = service(0.5).answer("上海亲子怎么安排", null, null);

        assertThat(answer.message()).contains("无关文档");
        verify(searchService, never()).search(anyString(), anyInt());
    }

    @Test
    @DisplayName("搜索无结果：明确说「联网也没有找到」，不伪装成有资料")
    void webNoResultsIsReported() {
        when(searchService.search(anyString(), anyInt())).thenReturn(new SearchService.SearchResult(
                List.of(), SearchService.Status.NO_RESULTS, "没有找到相关网页", Instant.now()));

        RagService.RagAnswer answer = service(0.01).answer("冷门问题", null, null);

        assertThat(answer.message()).contains("暂无可靠资料").contains("联网搜索也没有找到");
        assertThat(answer.sources()).isEmpty();
    }

    @Test
    @DisplayName("搜索不可用：保留原拒答文案并附原因，不把问答打成失败")
    void webUnavailableKeepsHonestAnswer() {
        when(searchService.search(anyString(), anyInt())).thenReturn(new SearchService.SearchResult(
                List.of(), SearchService.Status.UNAVAILABLE, "搜索服务 Key 无效或缺失（TAVILY_API_KEY）", Instant.now()));

        RagService.RagAnswer answer = service(0.01).answer("冷门问题", null, null);

        assertThat(answer.message()).contains("暂无可靠资料").contains("Key 无效");
        assertThat(answer.citations()).isEmpty();
    }

    @Test
    @DisplayName("未注入搜索（纯单测/未配置）：行为与接入前一致")
    void missingSearchServiceKeepsLegacyBehaviour() {
        RagService ragService = service(0.01);
        ReflectionTestUtils.setField(ragService, "searchService", null);

        RagService.RagAnswer answer = ragService.answer("冷门问题", null, null);

        assertThat(answer.message()).contains("暂无可靠资料");
        assertThat(answer.sources()).isEmpty();
    }
}
