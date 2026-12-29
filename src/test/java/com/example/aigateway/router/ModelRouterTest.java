package com.example.aigateway.service.router;

import com.example.aigateway.config.ProviderProperties;
import com.example.aigateway.service.circuitbreaker.ProviderCircuitBreaker;
import com.example.aigateway.service.health.ProviderHealthChecker;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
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
        ModelRouter router = new ModelRouter(props, cb, new ProviderHealthChecker(props));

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
        ModelRouter router = new ModelRouter(props, cb, new ProviderHealthChecker(props));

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
        ModelRouter router = new ModelRouter(props, cb, new ProviderHealthChecker(props));

        for (int i = 0; i < 100; i++) {
            var picked = router.pick("test");
            assertEquals("p2", picked.getName());
        }
    }

    @Test
    void testUnhealthyProviderSkipped() throws Exception {
        // 一个本地假健康端点（返回 200），一个必然连接失败（端口 1）
        com.sun.net.httpserver.HttpServer fake = com.sun.net.httpserver.HttpServer.create(new InetSocketAddress(0), 0);
        fake.createContext("/v1/models", exchange -> {
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        fake.start();
        try {
            ProviderProperties props = new ProviderProperties();
            ProviderProperties.Provider bad = new ProviderProperties.Provider();
            bad.setName("bad");
            bad.setBaseUrl("http://127.0.0.1:1");
            bad.setApiKey("x");
            bad.setEnabled(true);
            bad.setWeight(80);
            bad.setModels(List.of("test"));

            ProviderProperties.Provider good = new ProviderProperties.Provider();
            good.setName("good");
            good.setBaseUrl("http://127.0.0.1:" + fake.getAddress().getPort());
            good.setApiKey("x");
            good.setEnabled(true);
            good.setWeight(20);
            good.setModels(List.of("test"));

            props.setProviders(List.of(bad, good));

            ProviderHealthChecker healthChecker = new ProviderHealthChecker(props);
            // 连续 4 次探活失败 → bad 进入 UNHEALTHY
            for (int i = 0; i < 4; i++) healthChecker.pingAll();
            assertEquals(ProviderHealthChecker.HealthStatus.UNHEALTHY, healthChecker.getStatus("bad"));

            ModelRouter router = new ModelRouter(props, new ProviderCircuitBreaker(props), healthChecker);
            for (int i = 0; i < 50; i++) {
                assertEquals("good", router.pick("test").getName());
            }
        } finally {
            fake.stop(0);
        }
    }
}
