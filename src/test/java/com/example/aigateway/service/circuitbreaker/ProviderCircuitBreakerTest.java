package com.example.aigateway.service.circuitbreaker;

import com.example.aigateway.config.ProviderProperties;
import com.example.aigateway.service.provider.OpenAiCompatProvider;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ProviderCircuitBreaker 单元测试
 */
class ProviderCircuitBreakerTest {

    private ProviderProperties props() {
        ProviderProperties props = new ProviderProperties();
        ProviderProperties.Provider p = new ProviderProperties.Provider();
        p.setName("p1");
        p.setEnabled(true);
        p.setModels(List.of("test"));
        props.setProviders(List.of(p));
        return props;
    }

    @Test
    void testExecutePreservesCheckedExceptionType() {
        ProviderCircuitBreaker cb = new ProviderCircuitBreaker(props());
        OpenAiCompatProvider.ProviderHttpException ex = assertThrows(
                OpenAiCompatProvider.ProviderHttpException.class,
                () -> cb.execute("p1", () -> {
                    throw new OpenAiCompatProvider.ProviderHttpException(400, "bad request");
                }));
        assertEquals(400, ex.statusCode, "异常不能被包成 RuntimeException，否则上层拿不到状态码");
    }

    @Test
    void testBreakerOpensAfterFailureRateExceeded() throws Exception {
        ProviderCircuitBreaker cb = new ProviderCircuitBreaker(props());
        // 滑动窗口 20 次，全部失败 → 失败率 100% > 50% → OPEN
        for (int i = 0; i < 20; i++) {
            try {
                cb.execute("p1", () -> {
                    throw new OpenAiCompatProvider.ProviderHttpException(500, "boom");
                });
            } catch (Exception ignored) {
            }
        }
        assertFalse(cb.isAvailable("p1"), "连续失败 20 次后熔断器应处于 OPEN");
    }
}
