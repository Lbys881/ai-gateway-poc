package com.example.aigateway.service.rag;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 内存向量存储 - 存文档向量 + 余弦相似度检索
 *
 * 面试话术:
 * "PoC 用内存版 VectorStore 就够了——ConcurrentHashMap 存 docId → (向量, 原文)，
 *  检索时算余弦相似度 TopK。生产换 Milvus/ES kNN，接口不用变。
 *  这和银行网关做的'配置热更内存缓存'思路一致——先内存版快速验证，生产换分布式存储。"
 */
@Slf4j
@Component
public class VectorStore {

    /** docId → VectorEntry */
    private final Map<String, VectorEntry> store = new ConcurrentHashMap<>();

    public record VectorEntry(String docId, double[] vector, String content, long timestamp) {}

    /** 写入一个向量 */
    public void upsert(String docId, double[] vector, String content) {
        store.put(docId, new VectorEntry(docId, vector, content, System.currentTimeMillis()));
        log.info("[vector] upsert docId={}", docId);
    }

    /** 批量写入 */
    public void upsertBatch(List<VectorEntry> entries) {
        for (VectorEntry e : entries) {
            store.put(e.docId(), e);
        }
        log.info("[vector] upsertBatch count={}", entries.size());
    }

    /** 删除 */
    public void delete(String docId) {
        store.remove(docId);
    }

    /** 按 docId 取向量条目（HNSW 检索命中后回表取原文） */
    public VectorEntry get(String docId) {
        return store.get(docId);
    }

    /** 清空 */
    public void clear() {
        store.clear();
        log.warn("[vector] cleared all entries");
    }

    /** 数量 */
    public int size() {
        return store.size();
    }

    /**
     * 余弦相似度 TopK 检索
     * @param queryVec 查询向量
     * @param k 返回前 K 条
     * @return 按相似度降序的结果列表
     */
    public List<ScoredEntry> search(double[] queryVec, int k) {
        if (store.isEmpty()) return List.of();

        List<ScoredEntry> scored = new ArrayList<>();
        for (VectorEntry entry : store.values()) {
            double sim = cosineSimilarity(queryVec, entry.vector());
            scored.add(new ScoredEntry(entry, sim));
        }

        scored.sort((a, b) -> Double.compare(b.score(), a.score()));
        List<ScoredEntry> topK = scored.subList(0, Math.min(k, scored.size()));

        log.info("[vector] search topK={} from={}", topK.size(), store.size());
        return topK;
    }

    public record ScoredEntry(VectorEntry entry, double score) {}

    /** 余弦相似度 */
    private double cosineSimilarity(double[] a, double[] b) {
        if (a.length != b.length) return 0.0;
        double dot = 0.0, normA = 0.0, normB = 0.0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            normA += a[i] * a[i];
            normB += b[i] * b[i];
        }
        if (normA == 0 || normB == 0) return 0.0;
        return dot / (Math.sqrt(normA) * Math.sqrt(normB));
    }
}
