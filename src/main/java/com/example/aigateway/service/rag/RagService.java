package com.example.aigateway.service.rag;

import com.example.aigateway.service.provider.EmbeddingProvider;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.*;

/**
 * RAG 服务 - 文档入库 → 向量化 → 检索
 *
 * 面试话术:
 * "RAG 三件套——入库（调 Embedding Provider 拿向量）、存储（VectorStore 内存版）、
 *  检索（余弦相似度 TopK）。查出来的内容直接拼到 Prompt 里喂给 Chat。
 *  加了 threshold 阈值——相似度低于 0.5 的不返回，避免噪声。"
 */
@Slf4j
@Component
public class RagService {

    private final EmbeddingProvider embeddingProvider;
    private final VectorStore vectorStore;

    /** 默认 Embedding 模型 */
    private static final String DEFAULT_EMBEDDING_MODEL = "text-embedding-v2";

    public RagService(EmbeddingProvider embeddingProvider, VectorStore vectorStore) {
        this.embeddingProvider = embeddingProvider;
        this.vectorStore = vectorStore;
    }

    /**
     * 入库：文档 → 向量化 → 存 VectorStore
     * @param model Embedding 模型名
     * @param apiKey 调用方 Key
     * @param documents docId → content
     */
    public int ingest(String model, String apiKey, Map<String, String> documents) throws Exception {
        if (model == null) model = DEFAULT_EMBEDDING_MODEL;

        List<String> ids = new ArrayList<>(documents.keySet());
        List<String> contents = new ArrayList<>(documents.values());

        // 批量向量化
        List<double[]> embeddings = embeddingProvider.embed(model, contents, apiKey);
        if (embeddings.size() != ids.size()) {
            throw new RuntimeException("embedding count mismatch");
        }

        for (int i = 0; i < ids.size(); i++) {
            vectorStore.upsert(ids.get(i), embeddings.get(i), contents.get(i));
        }

        log.info("[rag] ingest count={} model={}", ids.size(), model);
        return ids.size();
    }

    /** 入库（默认模型） */
    public int ingest(String apiKey, Map<String, String> documents) throws Exception {
        return ingest(DEFAULT_EMBEDDING_MODEL, apiKey, documents);
    }

    /**
     * 检索：query → 向量化 → TopK 相似文档
     * @param query 查询文本
     * @param k 返回条数
     * @param threshold 相似度阈值（0-1），低于此值过滤
     */
    public List<VectorStore.ScoredEntry> retrieve(String query, int k, double threshold) throws Exception {
        List<double[]> embeddings = embeddingProvider.embed(DEFAULT_EMBEDDING_MODEL, List.of(query), "anonymous");
        if (embeddings.isEmpty()) return List.of();

        List<VectorStore.ScoredEntry> results = vectorStore.search(embeddings.get(0), k);
        return results.stream()
                .filter(r -> r.score() >= threshold)
                .toList();
    }

    /** 检索（默认 k=5, threshold=0.5） */
    public List<VectorStore.ScoredEntry> retrieve(String query) throws Exception {
        return retrieve(query, 5, 0.5);
    }

    /** 存储中现有文档数 */
    public int count() {
        return vectorStore.size();
    }
}
