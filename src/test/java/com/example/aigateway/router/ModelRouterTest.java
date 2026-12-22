package com.example.aigateway.service.router;

import com.example.aigateway.config.ProviderProperties;
import com.example.aigateway.service.circuitbreaker.ProviderCircuitBreaker;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ModelRouter 单元测试
 */
class ModelRouterTest {

    @Test
    void testWeightedPickDistribution() {
        // 2 个 Provider，权重 80:20，跑 1000 次看分布
        ProviderProperties props = new ProviderProperties();
        ProviderProperties.Provider p1 = new ProviderProperties.Provider();
        p1.setName("p1");
        p1.setWeight(80);
        p1.setEnabled(true);
        p1.setModels(List.of("test-model"));

        ProviderProperties.Provider p2 = new ProviderProperties.Provider();
        p2.setName("p2");
        p2.setWeight(20);
        p2.setEnabled(true);
        p2.setModels(List.of("test-model"));

        props.setProviders(List.of(p1, p2));

        ProviderCircuitBreaker cb = new ProviderCircuitBreaker(props);
        ModelRouter router = new ModelRouter(props, cb);

        int countP1 = 0, countP2 = 0;
        for (int i = 0; i < 1000; i++) {
            var picked = router.pick("test-model");
            if ("p1".equals(picked.getName())) countP1++;
            else countP2++;
        }

        // 80:20 的分布，允许 ±10% 误差
        assertTrue(countP1 > 700 && countP1 < 900, "p1 应在 700-900 之间, 实际: " + countP1);
        assertTrue(countP2 > 100 && countP2 < 300, "p2 应在 100-300 之间, 实际: " + countP2);
    }

    @Test
    void testNoProviderSupportsModel() {
        ProviderProperties props = new ProviderProperties();
        ProviderProperties.Provider p = new ProviderProperties.Provider();
        p.setName("p1");
        p.setEnabled(true);
        p.setModels(List.of("model-a"));
        props.setProviders(List.of(p));

        ProviderCircuitBreaker cb = new ProviderCircuitBreaker(props);
        ModelRouter router = new ModelRouter(props, cb);

        assertThrows(IllegalArgumentException.class, () -> router.pick("model-b"));
    }

    @Test
    void testDisabledProviderSkipped() {
        ProviderProperties props = new ProviderProperties();
        ProviderProperties.Provider p1 = new ProviderProperties.Provider();
        p1.setName("p1");
        p1.setEnabled(false);  // 禁用
        p1.setWeight(80);
        p1.setModels(List.of("test"));

        ProviderProperties.Provider p2 = new ProviderProperties.Provider();
        p2.setName("p2");
        p2.setEnabled(true);
        p2.setWeight(20);
        p2.setModels(List.of("test"));

        props.setProviders(List.of(p1, p2));

        ProviderCircuitBreaker cb = new ProviderCircuitBreaker(props);
        ModelRouter router = new ModelRouter(props, cb);

        for (int i = 0; i < 100; i++) {
            var picked = router.pick("test");
            assertEquals("p2", picked.getName());
        }
    }
}
