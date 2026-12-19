package com.travel.agent.rag;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/** 无 API Key 时的本地哈希实现：确定性、批量与查询一致、L2 归一化 */
class HashEmbeddingServiceTest {

    private final HashEmbeddingService service = new HashEmbeddingService();

    @Test
    void embedsDocumentsInOrderAndMatchesQueryVectors() {
        List<String> texts = List.of("杭州西湖景区", "北京故宫博物院", "");
        List<float[]> vectors = service.embedDocuments(texts);

        assertThat(vectors).hasSize(3);
        for (float[] vector : vectors) {
            assertThat(vector).hasSize(HashEmbeddingService.DIM);
        }
        assertThat(vectors.get(0)).containsExactly(service.embedQuery("杭州西湖景区"));
        assertThat(vectors.get(1)).containsExactly(service.embedQuery("北京故宫博物院"));
        // 空文本返回全零向量，不抛异常
        assertThat(vectors.get(2)).containsOnly(0.0f);
    }

    @Test
    void vectorsAreL2NormalizedAndDeterministic() {
        float[] first = service.embedQuery("杭州西湖");
        float[] second = service.embedQuery("杭州西湖");
        assertThat(first).containsExactly(second);

        double norm = 0;
        for (float v : first) {
            norm += (double) v * v;
        }
        assertThat(Math.sqrt(norm)).isCloseTo(1.0, within(1e-5));
    }

    @Test
    void emptyInputReturnsEmptyList() {
        assertThat(service.embedDocuments(List.of())).isEmpty();
        assertThat(service.embedDocuments(null)).isEmpty();
        assertThat(service.embedQuery(null)).hasSize(HashEmbeddingService.DIM).containsOnly(0.0f);
    }
}
