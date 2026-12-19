package com.travel.agent.rag;

import com.fasterxml.jackson.databind.JsonNode;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * OpenAI 兼容 Embeddings：备用真实实现，可对接 OpenAI / SiliconFlow / 智谱等
 * {@code POST {base-url}/embeddings} 端点。文档请求传数组，查询请求传单条字符串。
 */
@Component
public class OpenAIEmbeddingService extends AbstractRemoteEmbeddingService {

    private final EmbeddingProperties props;
    private final RestClient client;

    @Autowired
    public OpenAIEmbeddingService(EmbeddingProperties props, HashEmbeddingService fallback, MeterRegistry meterRegistry) {
        super(fallback, meterRegistry);
        this.props = props;
        EmbeddingProperties.OpenAi openai = props.getOpenai();
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(openai.getConnectTimeoutMs());
        factory.setReadTimeout(openai.getReadTimeoutMs());
        this.client = RestClient.builder()
                .baseUrl(trimTrailingSlash(openai.getBaseUrl(), "https://api.openai.com/v1"))
                .requestFactory(factory)
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + openai.getApiKey())
                .defaultHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .build();
    }

    /** 不注入指标的构造：单测直接构造时使用 */
    public OpenAIEmbeddingService(EmbeddingProperties props, HashEmbeddingService fallback) {
        this(props, fallback, null);
    }

    @Override
    protected boolean usable() {
        return props.getOpenai().usable();
    }

    @Override
    protected String providerName() {
        return "openai-compatible:" + props.getOpenai().getModel();
    }

    @Override
    protected List<float[]> request(List<String> inputs, boolean forQuery) {
        EmbeddingProperties.OpenAi openai = props.getOpenai();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", openai.getModel());
        body.put("input", forQuery ? inputs.get(0) : inputs);
        JsonNode resp = client.post()
                .uri("/embeddings")
                .body(body)
                .retrieve()
                .body(JsonNode.class);
        return parseVectors(resp, inputs.size());
    }
}
