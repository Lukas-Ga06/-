package com.travel.agent.rag;

import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * 真实 Embedding 的<b>质量验收</b>（人工按需运行，不进 CI）。
 *
 * <p>默认 provider=auto：JINA_API_KEY 存在时优先使用 Jina；否则使用 OpenAI 兼容备用端点（EMBEDDING_API_KEY）。
 * 运行方式（开关只认进程环境变量，Key 可由 .env.local 经 spring.config.import 读入）：
 *
 * <pre>
 * $env:EMBEDDING_LIVE = "true"
 * $env:JINA_API_KEY = "&lt;key&gt;"            # 或写入 .env.local
 * # 可选：$env:EMBEDDING_LIVE_PROVIDER = "openai" 验证 OpenAI 兼容备用实现；缺省 auto
 * mvn -B -Dtest=EmbeddingLiveTest -DfailIfNoTests=false test
 * </pre>
 *
 * <p><b>断言口径</b>：不断言具体余弦值（模型/版本会变），只断言「同义/同主题 > 无关主题 + 余量」；
 * 这是质量验收，不是排序基准。
 *
 * <p><b>假绿防线</b>：{@link AbstractRemoteEmbeddingService} 在上游失败后会锁存降级、把本地哈希向量
 * 当成结果返回而不抛异常。因此每个用例开头都要求 {@link EmbeddingProviderProbe#realProviderVector()}
 * 命中真实 provider：探针向量与本地哈希逐字节相同即失败，失败信息带配置、降级计数与上游原始错误去向。
 *
 * <p>成本：一次运行约 4 次短文本 embedding 调用（1 次探针 + 1 次批量文档 + 2 次查询），不重建知识库、不写库。
 */
@EnabledIfEnvironmentVariable(named = "EMBEDDING_LIVE", matches = "true")
@SpringBootTest
@ActiveProfiles("test")
class EmbeddingLiveTest {

    /** 余弦相似度余量：同主题应明显高于无关主题（不是精确阈值，防上游模型波动打脸） */
    private static final double MARGIN = 0.05;

    private static final String LIVE_PROVIDER = liveProvider();

    @Autowired
    private EmbeddingService embeddingService;

    @Autowired
    private HashEmbeddingService hashEmbeddingService;

    @Autowired
    private EmbeddingProperties properties;

    @Autowired
    private MeterRegistry meterRegistry;

    /** 测试 profile 默认强制 hash；LiveTest 显式打开自动选择（有 Key 的真实 provider） */
    @DynamicPropertySource
    static void liveEmbeddingProvider(DynamicPropertyRegistry registry) {
        registry.add("travel.embedding.provider", () -> LIVE_PROVIDER);
    }

    private static String liveProvider() {
        String env = System.getenv("EMBEDDING_LIVE_PROVIDER");
        return env == null || env.isBlank() ? "auto" : env.trim().toLowerCase();
    }

    @Test
    @DisplayName("真实服务被激活：provider 未降级、维度与归一化正确")
    void realProviderIsActive() {
        assertThat(properties.activeProvider())
                .as("需要至少配置一个真实 Embedding API Key（JINA_API_KEY 或 EMBEDDING_API_KEY）")
                .isNotEqualTo(EmbeddingProperties.Provider.HASH);
        assertThat(embeddingService)
                .as("启用后 @Primary 的真实实现必须接管（不是本地哈希兜底）")
                .isInstanceOfAny(JinaEmbeddingService.class, OpenAIEmbeddingService.class);
        if ("openai".equals(LIVE_PROVIDER)) {
            assertThat(embeddingService)
                    .as("EMBEDDING_LIVE_PROVIDER=openai 时必须使用 OpenAI 兼容备用实现")
                    .isInstanceOf(OpenAIEmbeddingService.class);
        } else if (properties.getJina().usable()) {
            assertThat(embeddingService)
                    .as("JINA_API_KEY 已配置时 auto 必须优先选择 Jina")
                    .isInstanceOf(JinaEmbeddingService.class);
        }

        float[] vector = requireRealProvider();
        assertThat(vector).as("真实 embedding 不能返回空向量").isNotEmpty();
        if (embeddingService instanceof JinaEmbeddingService && properties.getJina().getDimensions() > 0) {
            assertThat(vector).as("Jina 返回维度应与配置一致")
                    .hasSize(properties.getJina().getDimensions());
        }
        double norm = 0;
        for (float value : vector) {
            norm += (double) value * value;
        }
        assertThat(Math.sqrt(norm)).as("服务应输出归一化向量，余弦相似度才可直接点积").isCloseTo(1.0, within(1e-3));
    }

    @Test
    @DisplayName("语义质量：批量文档与查询向量同主题明显比无关主题更近（两座城市各一组）")
    void semanticSimilarityBeatsUnrelatedTopic() {
        requireRealProvider();
        List<float[]> docs = embeddingService.embedDocuments(List.of(
                "杭州西湖景区", "西湖风景名胜区", "汽车维修保养",
                "北京故宫博物院", "紫禁城", "手机屏幕维修"));
        assertThat(docs).hasSize(6);
        for (float[] doc : docs) {
            assertThat(doc).as("批量文档向量不能为空").isNotEmpty();
        }

        float[] westLakeQuery = embeddingService.embedQuery("西湖风景名胜区");
        double sameTopic = cosine(westLakeQuery, docs.get(0));
        double unrelated = cosine(westLakeQuery, docs.get(2));
        assertThat(sameTopic)
                .as("同义地标（查询：西湖风景名胜区 ↔ 文档：杭州西湖景区）余弦 %.4f 应高于无关主题 %.4f + %.2f",
                        sameTopic, unrelated, MARGIN)
                .isGreaterThan(unrelated + MARGIN);

        float[] forbiddenCityQuery = embeddingService.embedQuery("紫禁城");
        double sameTopic2 = cosine(forbiddenCityQuery, docs.get(3));
        double unrelated2 = cosine(forbiddenCityQuery, docs.get(5));
        assertThat(sameTopic2)
                .as("同义地标（查询：紫禁城 ↔ 文档：北京故宫博物院）余弦 %.4f 应高于无关主题 %.4f + %.2f",
                        sameTopic2, unrelated2, MARGIN)
                .isGreaterThan(unrelated2 + MARGIN);
    }

    /**
     * 断言这一轮确实走真实 provider，并返回这次真实调用的向量。
     */
    private float[] requireRealProvider() {
        EmbeddingProviderProbe probe = new EmbeddingProviderProbe(
                embeddingService, hashEmbeddingService, meterRegistry);
        float[] probed = probe.realProviderVector();
        assertThat(probed)
                .as(probe.failureReason(properties))
                .isNotNull();
        return probed;
    }

    private static double cosine(float[] left, float[] right) {
        int size = Math.min(left.length, right.length);
        double dot = 0;
        double leftNorm = 0;
        double rightNorm = 0;
        for (int i = 0; i < size; i++) {
            dot += (double) left[i] * right[i];
            leftNorm += (double) left[i] * left[i];
            rightNorm += (double) right[i] * right[i];
        }
        if (leftNorm == 0 || rightNorm == 0) {
            return 0;
        }
        return dot / Math.sqrt(leftNorm * rightNorm);
    }
}
