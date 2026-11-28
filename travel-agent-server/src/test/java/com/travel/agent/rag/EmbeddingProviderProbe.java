package com.travel.agent.rag;

import com.travel.agent.util.ExternalDegradationMetrics;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

import java.util.Arrays;

/**
 * 测试侧探针：判断 RAG 链路是真的在用真实 Embedding provider，还是已降级到本地哈希。
 *
 * <p>为什么需要：{@link OpenAiCompatibleEmbeddingService#embed} 在调用失败后按设计<b>锁存降级并返回本地哈希向量</b>，
 * 不抛异常。于是「Bean 类型是真实实现 + 向量非空 + 已归一化」三条在上游返回 401 之后仍然成立——
 * 2026-11-28 的真实验收就是这样拿到假绿（见 {@code docs/review/2026-11-28-real-provider-acceptance.md} §3.2）。
 *
 * <p>判定手段不改主代码、也不用反射：降级路径返回的就是 {@link LocalHashEmbeddingService#embed} 的输出本身，
 * 所以「探针文本的向量与本地哈希逐字节相同」⇔「这次调用没有经过真实 provider」。
 */
final class EmbeddingProviderProbe {

    /** 探针文本：真实 provider 生效时消耗一次短文本 embedding（按 bge-m3 公开价目表可忽略） */
    static final String PROBE_TEXT = "杭州西湖";

    private final EmbeddingService service;
    private final LocalHashEmbeddingService localHash;
    private final MeterRegistry meterRegistry;

    EmbeddingProviderProbe(EmbeddingService service, LocalHashEmbeddingService localHash, MeterRegistry meterRegistry) {
        this.service = service;
        this.localHash = localHash;
        this.meterRegistry = meterRegistry;
    }

    /**
     * 走一次真实调用并返回它的向量；已降级（或真实实现压根没装配）时返回 {@code null}。
     *
     * <p>返回值让调用方复用这次调用的向量，既证明「真实调用成功」，又不额外多发一次外呼。
     */
    float[] realProviderVector() {
        if (!(service instanceof OpenAiCompatibleEmbeddingService)) {
            return null;
        }
        float[] probed = service.embed(PROBE_TEXT);
        return Arrays.equals(probed, localHash.embed(PROBE_TEXT)) ? null : probed;
    }

    /** 一行链路身份，写进测试输出：让绿色读数不能被读成「真实 provider 质量」 */
    String identity(EmbeddingProperties properties, boolean realProvider) {
        String counters = "external.degraded{provider=embedding}=" + countersText();
        if (realProvider) {
            return "openai-compatible(base-url=" + properties.getBaseUrl()
                    + ", model=" + properties.getModel() + ", " + counters + ")";
        }
        return "local-hash(" + LocalHashEmbeddingService.DIM + " 维, travel.embedding.enabled="
                + properties.isEnabled() + ", " + counters + ")";
    }

    /** 可读的失败原因：现在是什么实现、探针证据、降级计数、上游原始错误该去哪看 */
    String failureReason(EmbeddingProperties properties) {
        StringBuilder reason = new StringBuilder("真实 Embedding provider 未生效：");
        if (!(service instanceof OpenAiCompatibleEmbeddingService)) {
            reason.append("当前 EmbeddingService 是 ").append(service.getClass().getSimpleName())
                    .append("，真实实现未装配（travel.embedding.enabled=").append(properties.isEnabled())
                    .append("、api-key ").append(hasApiKey(properties) ? "已设置" : "为空").append("）");
        } else {
            reason.append("探针「").append(PROBE_TEXT).append("」的向量与本地哈希（")
                    .append(LocalHashEmbeddingService.DIM).append(" 维）逐字节相同，说明这次调用走了降级路径")
                    .append("（travel.embedding.enabled=").append(properties.isEnabled())
                    .append("、base-url=").append(properties.getBaseUrl())
                    .append("、model=").append(properties.getModel()).append("）");
        }
        reason.append("；external.degraded{provider=embedding}=").append(countersText())
                .append("；上游原始错误见同一轮日志里的「真实 Embedding 调用失败」一行（401 Unauthorized 打在这里）");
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

    private static boolean hasApiKey(EmbeddingProperties properties) {
        return properties.getApiKey() != null && !properties.getApiKey().isBlank();
    }
}