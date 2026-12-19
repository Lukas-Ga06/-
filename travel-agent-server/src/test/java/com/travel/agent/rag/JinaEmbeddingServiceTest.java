package com.travel.agent.rag;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/** Jina 正式实现：task adapter、批量/查询请求形态、响应解析与失败降级 */
class JinaEmbeddingServiceTest {

    private static final String EMBED_PATH = "/v1/embeddings";

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final HashEmbeddingService fallback = new HashEmbeddingService();
    private WireMockServer server;
    private JinaEmbeddingService service;

    @BeforeEach
    void start() {
        server = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        server.start();
        EmbeddingProperties props = new EmbeddingProperties();
        props.setProvider(EmbeddingProperties.Provider.JINA);
        props.getJina().setApiKey("jina-test-key");
        props.getJina().setBaseUrl("http://127.0.0.1:" + server.port() + "/v1");
        props.getJina().setModel("jina-embeddings-v3");
        props.getJina().setDimensions(4);
        service = new JinaEmbeddingService(props, fallback, registry);
    }

    @AfterEach
    void stop() {
        server.stop();
    }

    @Test
    void embedDocumentsUsesPassageTaskAndBatchInput() {
        server.stubFor(post(urlPathEqualTo(EMBED_PATH)).willReturn(aResponse()
                .withStatus(200)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"data\":["
                        + "{\"index\":1,\"embedding\":[0.0,5.0,0.0,0.0]},"
                        + "{\"index\":0,\"embedding\":[3.0,4.0,0.0,0.0]}]}")));

        List<float[]> vectors = service.embedDocuments(List.of("杭州西湖景区", "汽车维修保养"));

        assertThat(vectors).hasSize(2);
        assertThat(vectors.get(0)[0]).isCloseTo(0.6f, within(1e-6f));
        assertThat(vectors.get(0)[1]).isCloseTo(0.8f, within(1e-6f));
        assertThat(vectors.get(1)[1]).isCloseTo(1.0f, within(1e-6f));

        server.verify(postRequestedFor(urlPathEqualTo(EMBED_PATH))
                .withHeader("Authorization", equalTo("Bearer jina-test-key"))
                .withRequestBody(matchingJsonPath("$.model", equalTo("jina-embeddings-v3")))
                .withRequestBody(matchingJsonPath("$.task", equalTo("retrieval.passage")))
                .withRequestBody(matchingJsonPath("$.dimensions", equalTo("4")))
                .withRequestBody(matchingJsonPath("$.embedding_type", equalTo("float")))
                .withRequestBody(matchingJsonPath("$.input[0]", equalTo("杭州西湖景区")))
                .withRequestBody(matchingJsonPath("$.input[1]", equalTo("汽车维修保养"))));
    }

    @Test
    void embedQueryUsesQueryTask() {
        server.stubFor(post(urlPathEqualTo(EMBED_PATH)).willReturn(aResponse()
                .withStatus(200)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"data\":[{\"index\":0,\"embedding\":[3.0,4.0,0.0,0.0]}]}")));

        float[] vector = service.embedQuery("西湖风景名胜区");

        assertThat(vector).hasSize(4);
        assertThat(vector[0]).isCloseTo(0.6f, within(1e-6f));
        assertThat(vector[1]).isCloseTo(0.8f, within(1e-6f));

        server.verify(postRequestedFor(urlPathEqualTo(EMBED_PATH))
                .withRequestBody(matchingJsonPath("$.task", equalTo("retrieval.query")))
                .withRequestBody(matchingJsonPath("$.input[0]", equalTo("西湖风景名胜区"))));
    }

    @Test
    void failureFallsBackToHashAndLatches() {
        server.stubFor(post(urlPathEqualTo(EMBED_PATH)).willReturn(aResponse().withStatus(500)));

        assertThat(service.embedQuery("故宫攻略")).containsExactly(fallback.embedQuery("故宫攻略"));
        List<float[]> degraded = service.embedDocuments(List.of("文档一", "文档二"));
        assertThat(degraded.get(0)).containsExactly(fallback.embedQuery("文档一"));
        assertThat(degraded.get(1)).containsExactly(fallback.embedQuery("文档二"));
        server.verify(1, postRequestedFor(urlPathEqualTo(EMBED_PATH)));
    }

    @Test
    void missingApiKeyUsesHashWithoutCallingRemote() {
        EmbeddingProperties props = new EmbeddingProperties();
        props.setProvider(EmbeddingProperties.Provider.JINA);
        props.getJina().setBaseUrl("http://127.0.0.1:" + server.port() + "/v1");
        JinaEmbeddingService noKey = new JinaEmbeddingService(props, fallback, registry);

        assertThat(noKey.embedQuery("杭州西湖")).containsExactly(fallback.embedQuery("杭州西湖"));
        assertThat(noKey.embedDocuments(List.of("文档一"))).hasSize(1);
        server.verify(0, postRequestedFor(urlPathEqualTo(EMBED_PATH)));
    }

    @Test
    void emptyDocumentListReturnsEmptyWithoutRemoteCall() {
        assertThat(service.embedDocuments(List.of())).isEmpty();
        server.verify(0, postRequestedFor(urlPathEqualTo(EMBED_PATH)));
    }
}
