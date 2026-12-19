package com.travel.agent.rag;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Embedding 配置：Jina 为首选真实实现，OpenAI 兼容端点为备用，无 Key 时自动使用本地哈希。
 *
 * <p>{@code provider=auto}（默认）按优先级选择：Jina 有 Key → Jina；否则 OpenAI 兼容有 Key →
 * OpenAI；都没有 → 本地哈希。也可显式指定 {@code jina|openai|hash}；显式指定但缺少对应 Key 时
 * 回落本地哈希，应用仍可正常启动（选择器会记录 WARN）。
 */
@Data
@Component
@ConfigurationProperties(prefix = "travel.embedding")
public class EmbeddingProperties {

    public enum Provider {
        AUTO, JINA, OPENAI, HASH
    }

    private Provider provider = Provider.AUTO;
    private Jina jina = new Jina();
    private OpenAi openai = new OpenAi();

    /** 解析当前生效的 provider：真实实现仅在对应 API Key 非空时生效，否则回落本地哈希。 */
    public Provider activeProvider() {
        Provider configured = provider == null ? Provider.AUTO : provider;
        return switch (configured) {
            case HASH -> Provider.HASH;
            case JINA -> jina.usable() ? Provider.JINA : Provider.HASH;
            case OPENAI -> openai.usable() ? Provider.OPENAI : Provider.HASH;
            case AUTO -> jina.usable() ? Provider.JINA : (openai.usable() ? Provider.OPENAI : Provider.HASH);
        };
    }

    /** 当前生效的模型标识（仅用于日志与验收输出，不含 Key）。 */
    public String activeModel() {
        return switch (activeProvider()) {
            case JINA -> jina.getModel();
            case OPENAI -> openai.getModel();
            case HASH, AUTO -> "local-hash";
        };
    }

    @Data
    public static class Jina {
        private String apiKey = "";
        private String baseUrl = "https://api.jina.ai/v1";
        private String model = "jina-embeddings-v3";
        /** Jina v3 默认 1024 维；设为 <=0 时请求中不传 dimensions，由模型决定。 */
        private int dimensions = 1024;
        private String taskQuery = "retrieval.query";
        private String taskDocument = "retrieval.passage";
        private int connectTimeoutMs = 5000;
        private int readTimeoutMs = 15000;

        public boolean usable() {
            return apiKey != null && !apiKey.isBlank();
        }
    }

    @Data
    public static class OpenAi {
        private String apiKey = "";
        private String baseUrl = "https://api.openai.com/v1";
        private String model = "text-embedding-3-small";
        private int connectTimeoutMs = 5000;
        private int readTimeoutMs = 15000;

        public boolean usable() {
            return apiKey != null && !apiKey.isBlank();
        }
    }
}
