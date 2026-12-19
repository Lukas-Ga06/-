package com.travel.agent.rag;

import com.travel.agent.repository.RagDocumentRepository;
import com.travel.agent.support.IntegrationTestSupport;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 旅行问答检索评估集（P1）：把「RAG 到底能不能召回正确文档」变成可重复的断言。
 *
 * <p>指标口径（全部只看 top-K 的文档标题，不依赖 LLM）：
 * <ul>
 *   <li>Recall@K：期望文档出现在前 K 条命中的比例；</li>
 *   <li>MRR：第一个正确命中的排名倒数均值（第 1 名 = 1，第 2 名 = 0.5…）。</li>
 * </ul>
 *
 * <p><b>两档口径</b>：
 * <ul>
 *   <li><b>哈希基线档</b>（普通单测默认，{@code EMBEDDING_LIVE} 非 true）：阈值照旧，
 *       输出标明「本地哈希降级实现，不代表真实 provider 质量」；</li>
 *   <li><b>真实 provider 档</b>（{@code EMBEDDING_LIVE=true}）：显式打开 auto（Jina 优先 / OpenAI 兼容备用），
 *       先要求 {@link EmbeddingProviderProbe#realProviderVector()} 命中真实 provider，<b>降级直接失败</b>。</li>
 * </ul>
 */
class RagEvaluationTest extends IntegrationTestSupport {

    private static final int TOP_K = 5;

    /** 既有断言的下限，数值不变（Recall@5 ≥ 0.8、MRR ≥ 0.5），两档共用 */
    private static final double MIN_RECALL = 0.8;
    private static final double MIN_MRR = 0.5;

    private static final boolean LIVE_EMBEDDING = "true".equalsIgnoreCase(System.getenv("EMBEDDING_LIVE"));
    private static final String LIVE_PROVIDER = liveProvider();

    @DynamicPropertySource
    static void embeddingProvider(DynamicPropertyRegistry registry) {
        registry.add("travel.embedding.provider", () -> LIVE_EMBEDDING ? LIVE_PROVIDER : "hash");
    }

    private static String liveProvider() {
        String env = System.getenv("EMBEDDING_LIVE_PROVIDER");
        return env == null || env.isBlank() ? "auto" : env.trim().toLowerCase();
    }

    @Autowired
    private RagService ragService;

    @Autowired
    private RagDocumentRepository documentRepository;

    @Autowired
    private RagBootstrap ragBootstrap;

    @Autowired
    private VectorStore vectorStore;

    @Autowired
    private EmbeddingService embeddingService;

    @Autowired
    private HashEmbeddingService hashEmbeddingService;

    @Autowired
    private EmbeddingProperties embeddingProperties;

    @Autowired
    private MeterRegistry meterRegistry;

    /** 评估集：问题 + 城市过滤 + 期望文档标题 */
    private record Case(String question, String city, String expectedTitle) {}

    private static final List<Case> CASES = List.of(
            new Case("上海博物馆怎么预约，周一开门吗", "上海", "上海博物馆参观指南"),
            new Case("外滩什么时候去最好，要门票吗", "上海", "外滩游玩攻略"),
            new Case("故宫门票怎么预约，周一闭馆吗", "北京", "北京故宫游览须知"),
            new Case("下雨天户外景点怎么替换", null, "雨天旅行替代方案"),
            new Case("带孩子出行要注意什么", null, "带娃出行实用注意事项"),
            new Case("酒店离地铁近有什么好处", null, "城市地铁出行小贴士"),
            new Case("三天旅行预算怎么分配", null, "旅行预算分配建议"));

    @BeforeEach
    void seedAndReload() throws Exception {
        if (documentRepository.count() == 0) {
            ragBootstrap.run(null);
        }
        vectorStore.reload();
    }

    @Test
    @DisplayName("评估集：Recall@5 / MRR 达标，且已断言 provider 身份（哈希基线档 / 真实 provider 档）")
    void retrievalMeetsBaselineMetrics() {
        EmbeddingProviderProbe probe = new EmbeddingProviderProbe(
                embeddingService, hashEmbeddingService, meterRegistry);
        boolean realProvider = probe.realProviderVector() != null;
        boolean realExpected = LIVE_EMBEDDING
                || embeddingProperties.activeProvider() != EmbeddingProperties.Provider.HASH;
        String tier = realProvider
                ? "real-provider"
                : (realExpected ? "local-hash(已配置真实 provider 但已降级)" : "local-hash-baseline");
        System.out.printf("[RAG-EVAL] provider=%s tier=%s cases=%d%n",
                probe.identity(embeddingProperties, realProvider), tier, CASES.size());

        if (realExpected) {
            assertThat(realProvider)
                    .as("已要求真实 provider（EMBEDDING_LIVE=true 或生效 provider 非 hash）时阈值只允许在真实 provider 上通过：%s",
                            probe.failureReason(embeddingProperties))
                    .isTrue();
        } else {
            assertThat(realProvider)
                    .as("未启用真实 provider 时必须是本地哈希实现，本次读数才能算基线档")
                    .isFalse();
        }

        int hits = 0;
        double reciprocalRankSum = 0;
        for (Case evaluation : CASES) {
            List<RagCitation> results = ragService.searchWithCitations(
                    evaluation.question(), evaluation.city(), null, TOP_K);
            List<String> titles = results.stream().map(RagCitation::title).toList();
            int rank = titles.indexOf(evaluation.expectedTitle());
            if (rank >= 0) {
                hits++;
                reciprocalRankSum += 1.0 / (rank + 1);
            }
        }
        double recall = hits / (double) CASES.size();
        double mrr = reciprocalRankSum / CASES.size();
        String tierNote = realProvider
                ? "真实 provider 档"
                : "哈希基线档：本地哈希降级实现，只能证明检索链路未坏，不代表真实 provider 质量";

        System.out.printf("[RAG-EVAL] cases=%d recall@%d=%.3f mrr=%.3f%n", CASES.size(), TOP_K, recall, mrr);
        assertThat(recall).as("Recall@%d（%s）", TOP_K, tierNote).isGreaterThanOrEqualTo(MIN_RECALL);
        assertThat(mrr).as("MRR（%s）", tierNote).isGreaterThanOrEqualTo(MIN_MRR);
    }
}
