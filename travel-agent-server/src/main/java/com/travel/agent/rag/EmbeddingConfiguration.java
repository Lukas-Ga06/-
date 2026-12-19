package com.travel.agent.rag;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

/**
 * 按配置与 API Key 选择生效的 Embedding 实现：
 * Jina（首选）→ OpenAI 兼容（备用）→ 本地哈希（无 Key / 显式 hash）。
 */
@Configuration
@Slf4j
public class EmbeddingConfiguration {

    @Bean
    @Primary
    public EmbeddingService embeddingService(EmbeddingProperties props,
                                             HashEmbeddingService hash,
                                             JinaEmbeddingService jina,
                                             OpenAIEmbeddingService openai) {
        EmbeddingProperties.Provider active = props.activeProvider();
        if (props.getProvider() == EmbeddingProperties.Provider.JINA && active == EmbeddingProperties.Provider.HASH) {
            log.warn("travel.embedding.provider=jina 但未配置 JINA_API_KEY，回退本地哈希");
        } else if (props.getProvider() == EmbeddingProperties.Provider.OPENAI && active == EmbeddingProperties.Provider.HASH) {
            log.warn("travel.embedding.provider=openai 但未配置 OPENAI/EMBEDDING API Key，回退本地哈希");
        }
        EmbeddingService selected = switch (active) {
            case JINA -> jina;
            case OPENAI -> openai;
            case HASH, AUTO -> hash;
        };
        log.info("Embedding 生效实现: {}（配置 provider={}，生效 provider={}，model={}）",
                selected.getClass().getSimpleName(), props.getProvider(), active, props.activeModel());
        return selected;
    }
}
