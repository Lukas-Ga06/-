package com.travel.agent.rag;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 本地轻量 Embedding：对中文按字符一元/二元组做哈希投影到固定维度并 L2 归一化。
 * 无需 API Key 即可运行；词面匹配而非语义向量，是真实 Embedding 不可用时的兜底实现。
 */
@Component
public class HashEmbeddingService implements EmbeddingService {

    public static final int DIM = 256;

    @Override
    public List<float[]> embedDocuments(List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            return List.of();
        }
        List<float[]> vectors = new ArrayList<>(texts.size());
        for (String text : texts) {
            vectors.add(hash(text));
        }
        return vectors;
    }

    @Override
    public float[] embedQuery(String text) {
        return hash(text);
    }

    private float[] hash(String text) {
        double[] vector = new double[DIM];
        if (text == null || text.isBlank()) {
            return new float[DIM];
        }
        String t = text.toLowerCase().replaceAll("\\s+", "");
        for (int i = 0; i < t.length(); i++) {
            // 一元 + 二元组：二元组权重更高，保留少量词序信息
            int h1 = Math.abs(String.valueOf(t.charAt(i)).hashCode());
            vector[h1 % DIM] += 1.0;
            if (i + 1 < t.length()) {
                int h2 = Math.abs(t.substring(i, i + 2).hashCode());
                vector[h2 % DIM] += 1.5;
            }
        }
        double norm = 0;
        for (double v : vector) {
            norm += v * v;
        }
        norm = Math.sqrt(norm);
        float[] result = new float[DIM];
        if (norm > 0) {
            for (int i = 0; i < DIM; i++) {
                result[i] = (float) (vector[i] / norm);
            }
        }
        return result;
    }
}
