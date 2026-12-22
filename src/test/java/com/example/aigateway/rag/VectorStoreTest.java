package com.example.aigateway.service.rag;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * VectorStore 单元测试 - 验证余弦相似度检索逻辑
 *
 * 面试话术:
 * "单元测试覆盖核心逻辑——向量写入、删除、余弦相似度边界（零向量、完全相同、完全相反）。
 *  用 JUnit 5，Spring Boot Test 已经在 pom 里了。"
 */
class VectorStoreTest {

    private VectorStore store;

    @BeforeEach
    void setup() {
        store = new VectorStore();
    }

    @Test
    void testUpsertAndSize() {
        store.upsert("doc1", new double[]{1.0, 0.0, 0.0}, "内容1");
        store.upsert("doc2", new double[]{0.0, 1.0, 0.0}, "内容2");
        assertEquals(2, store.size());

        // 覆盖写入
        store.upsert("doc1", new double[]{0.5, 0.5, 0.0}, "新内容1");
        assertEquals(2, store.size());
    }

    @Test
    void testDelete() {
        store.upsert("doc1", new double[]{1.0, 0.0}, "内容1");
        store.delete("doc1");
        assertEquals(0, store.size());
    }

    @Test
    void testCosineSimilarityIdentical() {
        double[] vec = {1.0, 2.0, 3.0};
        store.upsert("a", vec, "完全相同");
        store.upsert("b", new double[]{0.0, 0.0, 1.0}, "不同方向");

        List<VectorStore.ScoredEntry> results = store.search(vec, 2);
        assertEquals(2, results.size());
        assertEquals("a", results.get(0).entry().docId());
        assertTrue(results.get(0).score() > 0.99);  // 几乎完全相同
    }

    @Test
    void testCosineSimilarityOrthogonal() {
        store.upsert("a", new double[]{1.0, 0.0}, "X轴");
        store.upsert("b", new double[]{0.0, 1.0}, "Y轴");

        List<VectorStore.ScoredEntry> results = store.search(new double[]{1.0, 0.0}, 2);
        assertEquals(0, Math.round(results.get(1).score() * 1000));  // 正交 ≈ 0
    }

    @Test
    void testCosineSimilarityOpposite() {
        store.upsert("a", new double[]{1.0, 0.0}, "正向");
        store.upsert("b", new double[]{-1.0, 0.0}, "反向");

        List<VectorStore.ScoredEntry> results = store.search(new double[]{1.0, 0.0}, 2);
        assertEquals(-1.0, Math.round(results.get(1).score() * 10.0) / 10.0, 0.01);
    }

    @Test
    void testTopK() {
        // 写入 10 个随机向量，只取 Top 3
        for (int i = 0; i < 10; i++) {
            double[] vec = new double[5];
            for (int j = 0; j < 5; j++) {
                vec[j] = Math.sin(i * 0.7 + j);
            }
            store.upsert("doc" + i, vec, "内容" + i);
        }

        List<VectorStore.ScoredEntry> results = store.search(new double[]{1, 0, 0, 0, 0}, 3);
        assertEquals(3, results.size());

        // 验证降序排列
        for (int i = 1; i < results.size(); i++) {
            assertTrue(results.get(i - 1).score() >= results.get(i).score());
        }
    }

    @Test
    void testEmptyStore() {
        List<VectorStore.ScoredEntry> results = store.search(new double[]{1, 0}, 5);
        assertTrue(results.isEmpty());
    }

    @Test
    void testZeroVector() {
        store.upsert("zero", new double[]{0, 0, 0}, "零向量");
        List<VectorStore.ScoredEntry> results = store.search(new double[]{1, 0, 0}, 5);
        // 零向量的余弦相似度应返回 0
        assertEquals(0.0, results.get(0).score(), 0.001);
    }
}
