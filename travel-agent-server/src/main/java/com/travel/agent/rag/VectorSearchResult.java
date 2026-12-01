package com.travel.agent.rag;

import com.travel.agent.entity.RagChunk;
import com.travel.agent.entity.RagDocument;
import lombok.AllArgsConstructor;
import lombok.Data;

/** 向量检索结果 */
@Data
@AllArgsConstructor
public class VectorSearchResult {
    private RagChunk chunk;
    private RagDocument document;
    private double score;

    /** 只拼 id 等安全字段：chunk/document 是实体，默认 toString 对排障没有意义 */
    @Override
    public String toString() {
        return "VectorSearchResult{chunkId=" + (chunk == null ? null : chunk.getId())
                + ", documentId=" + (document == null ? null : document.getId())
                + ", score=" + score + "}";
    }
}
