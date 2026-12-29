package com.example.aigateway.service.rag;

import com.example.aigateway.service.provider.EmbeddingProvider;
import com.example.aigateway.service.vector.HnswIndex;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.*;

/**
 * RAG 服务 - 文档入库 → 向量化 → 检索
 *
 * 面试话术:
 * "RAG 三件套——入库（调 Embedding Provider 拿向量）、存储（VectorStore 内存版）、
 *  检索（余弦相似度 TopK）。入库时同步写一份 HNSW 图索引；
 *  数据量小于阈值走暴力遍历（更准、无图构建开销），超过阈值自动切 HNSW 近似检索。
 *  查出来的内容直接拼到 Prompt 里喂给 Chat。
 *  加了 threshold 阈值——相似度低于 0.5 的不返回，避免噪声。"
 */
@Slf4j
@Component
public class RagService {

    private final EmbeddingProvider embeddingProvider;
    private final VectorStore vectorStore;
    private final HnswIndex hnswIndex;

    /** 默认 Embedding 模型 */
    private static final String DEFAULT_EMBEDDING_MODEL = "text-embedding-v2";

    /** 向量数达到该阈值后，检索从暴力余弦切换为 HNSW 近似最近邻 */
    @Value("${rag.hnsw-threshold:1000}")
    private int hnswThreshold = 1000;

    public RagService(EmbeddingProvider embeddingProvider, VectorStore vectorStore, HnswIndex hnswIndex) {
        this.embeddingProvider = embeddingProvider;
        this.vectorStore = vectorStore;
        this.hnswIndex = hnswIndex;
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
            String docId = ids.get(i);
            boolean isNew = vectorStore.get(docId) == null;
            vectorStore.upsert(docId, embeddings.get(i), contents.get(i));
            // HNSW 不支持原地更新，只有新文档才插入图索引；重复入库的文档走向量库覆盖
            if (isNew) hnswIndex.insert(embeddings.get(i), docId);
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

        List<VectorStore.ScoredEntry> results = search(embeddings.get(0), k);
        return results.stream()
                .filter(r -> r.score() >= threshold)
                .toList();
    }

    /** 小数据量走暴力余弦（精确），超过阈值走 HNSW 近似检索 + 回表取原文 */
    private List<VectorStore.ScoredEntry> search(double[] queryVec, int k) {
        if (hnswIndex.size() >= hnswThreshold) {
            List<VectorStore.ScoredEntry> results = new ArrayList<>();
            for (HnswIndex.Result r : hnswIndex.search(queryVec, k)) {
                VectorStore.VectorEntry entry = vectorStore.get(r.docId());
                if (entry != null) results.add(new VectorStore.ScoredEntry(entry, r.score()));
            }
            log.info("[rag] search via HNSW k={} indexed={} results={}", k, hnswIndex.size(), results.size());
            return results;
        }
        return vectorStore.search(queryVec, k);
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
