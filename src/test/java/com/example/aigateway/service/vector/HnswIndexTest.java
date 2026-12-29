package com.example.aigateway.service.vector;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/**
 * HnswIndex 单元测试
 */
class HnswIndexTest {

    @Test
    void testSearchFindsNearestCluster() {
        HnswIndex index = new HnswIndex();
        Random random = new Random(42);
        int dim = 16;
        int clusters = 10;

        // 10 个正交簇，每簇 10 个带噪声的向量
        for (int c = 0; c < clusters; c++) {
            double[] center = new double[dim];
            center[c] = 1.0;
            for (int i = 0; i < 10; i++) {
                double[] v = center.clone();
                for (int d = 0; d < dim; d++) v[d] += (random.nextDouble() - 0.5) * 0.05;
                index.insert(v, "c" + c + "-" + i);
            }
        }
        assertEquals(100, index.size());

        // 查询向量等于 3 号簇中心
        double[] query = new double[dim];
        query[3] = 1.0;
        List<HnswIndex.Result> results = index.search(query, 5);

        assertEquals(5, results.size());
        assertTrue(results.get(0).docId().startsWith("c3-"),
                "top1 应命中 3 号簇，实际: " + results.get(0).docId());
        assertTrue(results.get(0).score() > 0.9, "相似度应接近 1，实际: " + results.get(0).score());
    }

    @Test
    void testClear() {
        HnswIndex index = new HnswIndex();
        index.insert(new double[]{1, 0}, "a");
        index.insert(new double[]{0, 1}, "b");
        assertEquals(2, index.size());

        index.clear();
        assertEquals(0, index.size());
        assertTrue(index.search(new double[]{1, 0}, 1).isEmpty());
    }
}
