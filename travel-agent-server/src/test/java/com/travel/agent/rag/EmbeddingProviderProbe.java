package com.travel.agent.rag;

import com.travel.agent.util.ExternalDegradationMetrics;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

import java.util.Arrays;

/**
 * 测试侧探针：判断 RAG 链路是真的在用远端 Embedding provider，还是已降级到本地哈希。
 *
 * <p>为什么需要：远端实现在调用失败后按设计<b>锁存降级并返回本地哈希向量</b>，不抛异常。
 * 于是「Bean 类型是真实实现 + 向量非空 + 已归一化」在 401 之后也成立——2026-11-28 的真实验收
 * 就这样拿到过假绿（见 docs/ACCEPTANCE.md §0/§3）。
 *
 * <p>判定手段不改主代码、也不用反射：降级路径返回的就是 {@link HashEmbeddingService#embedQuery}
 * 的输出本身，所以「探针文本的向量与本地哈希逐字节相同」⇔「这次调用没有经过真实 provider」。
 */
final class EmbeddingProviderProbe {

    /** 探针文本：真实 provider 生效时消耗一次短文本 embedding */
    static final String PROBE_TEXT = "杭州西湖";

    private final EmbeddingService service;
    private final HashEmbeddingService localHash;
    private final MeterRegistry meterRegistry;

    EmbeddingProviderProbe(EmbeddingService service, HashEmbeddingService localHash, MeterRegistry meterRegistry) {
        this.service = service;
        this.localHash = localHash;
        this.meterRegistry = meterRegistry;
    }

    boolean isRemoteImplementation() {
        return service instanceof JinaEmbeddingService || service instanceof OpenAIEmbeddingService;
    }

    /**
     * 走一次真实调用并返回它的向量；已降级（或真实实现压根没装配）时返回 {@code null}。
     */
    float[] realProviderVector() {
        if (!isRemoteImplementation()) {
            return null;
        }
        float[] probed = service.embedQuery(PROBE_TEXT);
        return Arrays.equals(probed, localHash.embedQuery(PROBE_TEXT)) ? null : probed;
    }

    /** 一行链路身份，写进测试输出：让绿色读数不能被读成「真实 provider 质量」 */
    String identity(EmbeddingProperties properties, boolean realProvider) {
        String counters = "external.degraded{provider=embedding}=" + countersText();
        if (realProvider) {
            String remote = service instanceof JinaEmbeddingService
                    ? "jina(base-url=" + properties.getJina().getBaseUrl()
                            + ", model=" + properties.getJina().getModel()
                            + ", task=" + properties.getJina().getTaskQuery() + ")"
                    : "openai-compatible(base-url=" + properties.getOpenai().getBaseUrl()
                            + ", model=" + properties.getOpenai().getModel() + ")";
            return remote + "(" + counters + ")";
        }
        return "local-hash(" + HashEmbeddingService.DIM + " 维, configured=" + properties.getProvider()
                + ", active=" + properties.activeProvider() + ", " + counters + ")";
    }

    /** 可读的失败原因：现在是什么实现、探针证据、降级计数、上游原始错误该去哪看 */
    String failureReason(EmbeddingProperties properties) {
        StringBuilder reason = new StringBuilder("真实 Embedding provider 未生效：");
        if (!isRemoteImplementation()) {
            reason.append("当前 EmbeddingService 是 ").append(service.getClass().getSimpleName())
                    .append("，真实实现未装配（travel.embedding.provider=").append(properties.getProvider())
                    .append("，JINA_API_KEY ").append(hasText(properties.getJina().getApiKey()) ? "已设置" : "为空")
                    .append("，OpenAI/EMBEDDING API Key ")
                    .append(hasText(properties.getOpenai().getApiKey()) ? "已设置" : "为空").append("）");
        } else {
            reason.append("探针「").append(PROBE_TEXT).append("」的向量与本地哈希（")
                    .append(HashEmbeddingService.DIM).append(" 维）逐字节相同，说明这次调用走了降级路径")
                    .append("（configured=").append(properties.getProvider())
                    .append("、active=").append(properties.activeProvider())
                    .append("、base-url=").append(service instanceof JinaEmbeddingService
                            ? properties.getJina().getBaseUrl() : properties.getOpenai().getBaseUrl())
                    .append("、model=").append(properties.activeModel()).append("）");
        }
        reason.append("；external.degraded{provider=embedding}=").append(countersText())
                .append("；上游原始错误见同一轮日志里的「真实 Embedding 调用失败」一行（HTTP 状态与供应商错误码以那一行为准）");
        return reason.toString();
    }

    private String countersText() {
        long count = degradationCount();
        return count < 0 ? "指标不可读" : Long.toString(count);
    }

    /** {@code external.degraded{provider=embedding}} 的累计次数（多个 reason 求和）；读不到指标时返回 -1 */
    private long degradationCount() {
        if (meterRegistry == null) {
            return -1;
        }
        try {
            long total = 0;
            for (Counter counter : meterRegistry.find(ExternalDegradationMetrics.METRIC)
                    .tag("provider", ExternalDegradationMetrics.PROVIDER_EMBEDDING).counters()) {
                total += (long) counter.count();
            }
            return total;
        } catch (RuntimeException e) {
            // 指标故障不得反噬断言：探针的身份判定不依赖指标，这里只影响失败文案的可读性
            return -1;
        }
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
