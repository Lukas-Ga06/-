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

/** OpenAI 兼容备用实现：批量文档 / 单条查询请求形态、乱序响应还原、失败降级 */
class OpenAIEmbeddingServiceTest {

    private static final String EMBED_PATH = "/v1/embeddings";

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final HashEmbeddingService fallback = new HashEmbeddingService();
    private WireMockServer server;
    private OpenAIEmbeddingService service;

    @BeforeEach
    void start() {
        server = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        server.start();
        EmbeddingProperties props = new EmbeddingProperties();
        props.setProvider(EmbeddingProperties.Provider.OPENAI);
        props.getOpenai().setApiKey("test-key");
        props.getOpenai().setBaseUrl("http://127.0.0.1:" + server.port() + "/v1");
        props.getOpenai().setModel("text-embedding-test");
        service = new OpenAIEmbeddingService(props, fallback, registry);
    }

    @AfterEach
    void stop() {
        server.stop();
    }

    @Test
    void embedDocumentsSendsBatchAndRestoresIndexOrder() {
        server.stubFor(post(urlPathEqualTo(EMBED_PATH)).willReturn(aResponse()
                .withStatus(200)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"data\":["
                        + "{\"index\":1,\"embedding\":[0.0,5.0]},"
                        + "{\"index\":0,\"embedding\":[3.0,4.0]}]}")));

        List<float[]> vectors = service.embedDocuments(List.of("文档一", "文档二"));

        assertThat(vectors).hasSize(2);
        // index=0 是 [0.6, 0.8]，index=1 是 [0.0, 1.0]
        assertThat(vectors.get(0)[0]).isCloseTo(0.6f, within(1e-6f));
        assertThat(vectors.get(0)[1]).isCloseTo(0.8f, within(1e-6f));
        assertThat(vectors.get(1)[0]).isCloseTo(0.0f, within(1e-6f));
        assertThat(vectors.get(1)[1]).isCloseTo(1.0f, within(1e-6f));

        server.verify(postRequestedFor(urlPathEqualTo(EMBED_PATH))
                .withHeader("Authorization", equalTo("Bearer test-key"))
                .withRequestBody(matchingJsonPath("$.model", equalTo("text-embedding-test")))
                .withRequestBody(matchingJsonPath("$.input[0]", equalTo("文档一")))
                .withRequestBody(matchingJsonPath("$.input[1]", equalTo("文档二"))));
    }

    @Test
    void embedQuerySendsSingleInputAndNormalizesVector() {
        server.stubFor(post(urlPathEqualTo(EMBED_PATH)).willReturn(aResponse()
                .withStatus(200)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"data\":[{\"index\":0,\"embedding\":[3.0,4.0]}]}")));

        float[] vector = service.embedQuery("杭州西湖");

        assertThat(vector).hasSize(2);
        assertThat(vector[0]).isCloseTo(0.6f, within(1e-6f));
        assertThat(vector[1]).isCloseTo(0.8f, within(1e-6f));

        server.verify(postRequestedFor(urlPathEqualTo(EMBED_PATH))
                .withRequestBody(matchingJsonPath("$.input", equalTo("杭州西湖"))));
    }

    @Test
    void failureFallsBackToHashForDocumentsAndLatches() {
        server.stubFor(post(urlPathEqualTo(EMBED_PATH)).willReturn(aResponse().withStatus(429)));

        List<float[]> degraded = service.embedDocuments(List.of("文档一", "文档二"));

        assertThat(degraded).hasSize(2);
        assertThat(degraded.get(0)).containsExactly(fallback.embedQuery("文档一"));
        assertThat(degraded.get(1)).containsExactly(fallback.embedQuery("文档二"));

        // 已锁存：恢复后同一实例仍返回本地哈希且不再打远端
        server.resetAll();
        server.stubFor(post(urlPathEqualTo(EMBED_PATH)).willReturn(aResponse()
                .withStatus(200)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"data\":[{\"index\":0,\"embedding\":[3.0,4.0]}]}")));
        assertThat(service.embedQuery("再试一次")).containsExactly(fallback.embedQuery("再试一次"));
        server.verify(0, postRequestedFor(urlPathEqualTo(EMBED_PATH)));
    }
}
