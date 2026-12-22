package com.example.aigateway.service.circuitbreaker;

import com.example.aigateway.config.ProviderProperties;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Provider 熔断管理器 - 每个 Provider 一个独立 CircuitBreaker
 *
 * 面试话术:
 * "用 Resilience4j CircuitBreaker 做 Provider 级熔断。
 *  默认配置：滑动窗口 20 次，失败率 50% 就开路（OPEN），30 秒后半开（HALF_OPEN）。
 *  OPEN 期间直接抛 CallNotPermittedException，Router 收到后跳过这个 Provider，
 *  自动 fallback 到下一个。银行网关用 Sentinel 做类似的熔断，思路一致。"
 */
@Slf4j
@Component
public class ProviderCircuitBreaker {

    private final CircuitBreakerRegistry registry;
    private final Map<String, CircuitBreaker> breakers = new ConcurrentHashMap<>();
    private final ProviderProperties properties;

    @Value("${circuitbreaker.sliding-window-size:20}")
    private int slidingWindowSize;

    @Value("${circuitbreaker.failure-rate-threshold:50}")
    private int failureRateThreshold;

    @Value("${circuitbreaker.wait-duration-in-open-ms:30000}")
    private long waitDurationMs;

    public ProviderCircuitBreaker(ProviderProperties properties) {
        this.properties = properties;
        CircuitBreakerConfig config = CircuitBreakerConfig.custom()
                .slidingWindowSize(20)
                .failureRateThreshold(50)
                .waitDurationInOpenState(Duration.ofMillis(30000))
                .permittedNumberOfCallsInHalfOpenState(5)
                .build();
        this.registry = CircuitBreakerRegistry.of(config);
    }

    /** 懒加载每个 Provider 的 CircuitBreaker */
    public CircuitBreaker getBreaker(String providerName) {
        return breakers.computeIfAbsent(providerName, name -> {
            CircuitBreaker cb = registry.circuitBreaker(name);

            // 监听状态变化
            cb.getEventPublisher()
                    .onStateTransition(event -> {
                        log.warn("[circuitbreaker] provider={} state: {} → {}",
                                name,
                                event.getStateTransition().getFromState(),
                                event.getStateTransition().getToState());
                    })
                    .onCallNotPermitted(event -> {
                        log.warn("[circuitbreaker] provider={} OPEN, call not permitted", name);
                    });

            return cb;
        });
    }

    /** 检查 Provider 当前是否可用（非 OPEN 状态） */
    public boolean isAvailable(String providerName) {
        CircuitBreaker cb = breakers.get(providerName);
        if (cb == null) return true; // 没打过的 Provider 默认可用
        return cb.getState() != CircuitBreaker.State.OPEN;
    }

    /** 执行受保护的调用：成功 markSuccess，失败 markFailure */
    public <T> T execute(String providerName, CircuitBreakerSupplier<T> supplier) throws Exception {
        CircuitBreaker cb = getBreaker(providerName);
        return cb.executeSupplier(() -> {
            try {
                return supplier.get();
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }

    /** 获取所有 Provider 的熔断状态（给看板用） */
    public Map<String, String> getAllStates() {
        Map<String, String> states = new ConcurrentHashMap<>();
        for (ProviderProperties.Provider p : properties.getProviders()) {
            CircuitBreaker cb = breakers.get(p.getName());
            states.put(p.getName(), cb == null ? "CLOSED" : cb.getState().name());
        }
        return states;
    }

    @FunctionalInterface
    public interface CircuitBreakerSupplier<T> {
        T get() throws Exception;
    }
}
