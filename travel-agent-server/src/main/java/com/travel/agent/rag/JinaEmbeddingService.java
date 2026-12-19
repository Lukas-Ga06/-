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
 * Jina AI Embeddings：正式语义向量检索实现。
 *
 * <p>调用 {@code POST {base-url}/embeddings}，文档与查询分别使用 task adapter
 * （{@code retrieval.passage} / {@code retrieval.query}），支持批量文档向量化。
 */
@Component
public class JinaEmbeddingService extends AbstractRemoteEmbeddingService {

    private final EmbeddingProperties props;
    private final RestClient client;

    @Autowired
    public JinaEmbeddingService(EmbeddingProperties props, HashEmbeddingService fallback, MeterRegistry meterRegistry) {
        super(fallback, meterRegistry);
        this.props = props;
        EmbeddingProperties.Jina jina = props.getJina();
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(jina.getConnectTimeoutMs());
        factory.setReadTimeout(jina.getReadTimeoutMs());
        this.client = RestClient.builder()
                .baseUrl(trimTrailingSlash(jina.getBaseUrl(), "https://api.jina.ai/v1"))
                .requestFactory(factory)
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + jina.getApiKey())
                .defaultHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .build();
    }

    /** 不注入指标的构造：单测直接构造时使用 */
    public JinaEmbeddingService(EmbeddingProperties props, HashEmbeddingService fallback) {
        this(props, fallback, null);
    }

    @Override
    protected boolean usable() {
        return props.getJina().usable();
    }

    @Override
    protected String providerName() {
        return "jina:" + props.getJina().getModel();
    }

    @Override
    protected List<float[]> request(List<String> inputs, boolean forQuery) {
        EmbeddingProperties.Jina jina = props.getJina();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", jina.getModel());
        String task = forQuery ? jina.getTaskQuery() : jina.getTaskDocument();
        if (task != null && !task.isBlank()) {
            body.put("task", task);
        }
        if (jina.getDimensions() > 0) {
            body.put("dimensions", jina.getDimensions());
        }
        body.put("embedding_type", "float");
        body.put("input", inputs);
        JsonNode resp = client.post()
                .uri("/embeddings")
                .body(body)
                .retrieve()
                .body(JsonNode.class);
        return parseVectors(resp, inputs.size());
    }
}
