package com.travel.agent.rag;

import java.util.List;

/**
 * 统一 Embedding 接口：文档向量化与查询向量化分离，屏蔽具体供应商。
 *
 * <p>文档侧允许多条批量请求（Jina / OpenAI 都支持批量 /embeddings），查询侧单独请求，
 * 便于真实供应商按 retrieval.passage / retrieval.query 使用不同 task adapter。
 */
public interface EmbeddingService {

    List<float[]> embedDocuments(List<String> texts);

    float[] embedQuery(String text);
}
