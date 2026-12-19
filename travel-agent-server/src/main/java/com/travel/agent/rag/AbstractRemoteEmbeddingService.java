package com.travel.agent.rag;

import com.fasterxml.jackson.databind.JsonNode;
import com.travel.agent.util.ExternalDegradationMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.List;

/**
 * 远端 Embedding 的公共骨架：文档批量 / 查询单条分流、响应解析、L2 归一化与失败锁存降级。
 *
 * <p>一致性约束：一旦真实服务调用失败，本进程永久降级到本地哈希（degraded 锁存）——
 * 同一进程内混用两套向量空间会让余弦相似度失真，恢复需重启进程。
 */
@Slf4j
abstract class AbstractRemoteEmbeddingService implements EmbeddingService {

    private final HashEmbeddingService fallback;
    private final MeterRegistry meterRegistry;
    private volatile boolean degraded = false;

    protected AbstractRemoteEmbeddingService(HashEmbeddingService fallback, MeterRegistry meterRegistry) {
        this.fallback = fallback;
        this.meterRegistry = meterRegistry;
    }

    protected abstract boolean usable();

    protected abstract String providerName();

    protected abstract List<float[]> request(List<String> inputs, boolean forQuery) throws Exception;

    @Override
    public List<float[]> embedDocuments(List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            return List.of();
        }
        if (degraded || !usable()) {
            return fallback.embedDocuments(texts);
        }
        try {
            List<float[]> vectors = request(texts, false);
            if (vectors == null || vectors.size() != texts.size()) {
                throw new IllegalStateException("embedding 返回数量与输入不一致");
            }
            return vectors;
        } catch (Exception e) {
            degrade(e);
            return fallback.embedDocuments(texts);
        }
    }

    @Override
    public float[] embedQuery(String text) {
        if (degraded || !usable()) {
            return fallback.embedQuery(text);
        }
        try {
            List<float[]> vectors = request(List.of(text == null ? "" : text), true);
            if (vectors == null || vectors.isEmpty()) {
                throw new IllegalStateException("embedding 响应为空");
            }
            return vectors.get(0);
        } catch (Exception e) {
            degrade(e);
            return fallback.embedQuery(text);
        }
    }

    private void degrade(Exception e) {
        ExternalDegradationMetrics.record(meterRegistry, ExternalDegradationMetrics.PROVIDER_EMBEDDING, e);
        degraded = true;
        log.warn("真实 Embedding 调用失败（{}），本进程降级为本地哈希（保持向量空间一致，恢复需重启）: {}",
                providerName(), e.getMessage());
    }

    /**
     * 解析 OpenAI 兼容 / Jina 通用的 {@code {"data":[{"index":i,"embedding":[...]}]}} 响应：
     * 校验条数与非空、按 index 还原输入顺序并逐条 L2 归一化。
     */
    protected static List<float[]> parseVectors(JsonNode resp, int expected) {
        JsonNode data = resp == null ? null : resp.path("data");
        if (data == null || !data.isArray() || data.size() != expected) {
            throw new IllegalStateException("embedding 响应为空或数量不匹配");
        }
        float[][] ordered = new float[expected][];
        for (int i = 0; i < expected; i++) {
            JsonNode item = data.get(i);
            int index = item.has("index") && item.get("index").isInt() ? item.get("index").asInt() : i;
            if (index < 0 || index >= expected || ordered[index] != null) {
                throw new IllegalStateException("embedding 响应 index 非法: " + index);
            }
            JsonNode vectorNode = item.path("embedding");
            if (!vectorNode.isArray() || vectorNode.isEmpty()) {
                throw new IllegalStateException("embedding 响应为空");
            }
            float[] vector = new float[vectorNode.size()];
            double norm = 0;
            for (int j = 0; j < vectorNode.size(); j++) {
                vector[j] = (float) vectorNode.get(j).asDouble();
                norm += vector[j] * vector[j];
            }
            norm = Math.sqrt(norm);
            if (norm > 0) {
                for (int j = 0; j < vector.length; j++) {
                    vector[j] /= norm;
                }
            }
            ordered[index] = vector;
        }
        List<float[]> result = new ArrayList<>(expected);
        for (float[] vector : ordered) {
            if (vector == null) {
                throw new IllegalStateException("embedding 响应 index 不完整");
            }
            result.add(vector);
        }
        return result;
    }

    protected static String trimTrailingSlash(String url, String fallbackUrl) {
        if (url == null || url.isBlank()) {
            return fallbackUrl;
        }
        return url.replaceAll("/+$", "");
    }
}
