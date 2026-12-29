package com.example.aigateway.service.circuitbreaker;

import com.example.aigateway.config.ProviderProperties;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import jakarta.annotation.PostConstruct;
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

    private final Map<String, CircuitBreaker> breakers = new ConcurrentHashMap<>();
    private final ProviderProperties properties;

    private CircuitBreakerRegistry registry;

    @Value("${circuitbreaker.sliding-window-size:20}")
    private int slidingWindowSize = 20;

    @Value("${circuitbreaker.failure-rate-threshold:50}")
    private int failureRateThreshold = 50;

    @Value("${circuitbreaker.wait-duration-in-open-ms:30000}")
    private long waitDurationMs = 30000;

    @Value("${circuitbreaker.permitted-calls-in-half-open:5}")
    private int permittedCallsInHalfOpen = 5;

    public ProviderCircuitBreaker(ProviderProperties properties) {
        this.properties = properties;
        this.registry = CircuitBreakerRegistry.of(buildConfig());
    }

    /** @Value 字段在构造器之后注入，这里用注入后的值重建 Registry，让配置真正生效 */
    @PostConstruct
    public void init() {
        this.registry = CircuitBreakerRegistry.of(buildConfig());
        this.breakers.clear();
        log.info("[circuitbreaker] config slidingWindow={} failureRate={}% waitOpen={}ms halfOpenCalls={}",
                slidingWindowSize, failureRateThreshold, waitDurationMs, permittedCallsInHalfOpen);
    }

    private CircuitBreakerConfig buildConfig() {
        return CircuitBreakerConfig.custom()
                .slidingWindowSize(slidingWindowSize)
                .minimumNumberOfCalls(slidingWindowSize)  // 攒满一个窗口就评估失败率，不等 Resilience4j 默认的 100 次
                .failureRateThreshold(failureRateThreshold)
                .waitDurationInOpenState(Duration.ofMillis(waitDurationMs))
                .permittedNumberOfCallsInHalfOpenState(permittedCallsInHalfOpen)
                .build();
    }

    /** 运行时热更新熔断参数：重建 Registry 并丢弃旧的熔断器状态 */
    public void refresh(int slidingWindowSize, int failureRateThreshold, long waitDurationMs) {
        this.slidingWindowSize = slidingWindowSize;
        this.failureRateThreshold = failureRateThreshold;
        this.waitDurationMs = waitDurationMs;
        init();
        log.warn("[circuitbreaker] hot refresh slidingWindow={} failureRate={}% waitOpen={}ms",
                slidingWindowSize, failureRateThreshold, waitDurationMs);
    }

    /** 当前生效配置（热更新时用于补全未传的字段） */
    public Config currentConfig() {
        return new Config(slidingWindowSize, failureRateThreshold, waitDurationMs, permittedCallsInHalfOpen);
    }

    public record Config(int slidingWindowSize, int failureRateThreshold,
                         long waitDurationInOpenMs, int permittedCallsInHalfOpen) {}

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

    /** 执行受保护的调用：成功 markSuccess，失败 markFailure；原始异常类型原样抛出（不包装） */
    public <T> T execute(String providerName, CircuitBreakerSupplier<T> supplier) throws Exception {
        CircuitBreaker cb = getBreaker(providerName);
        try {
            // executeCheckedSupplier 保留受检异常，ProviderHttpException 的状态码不会丢
            return cb.executeCheckedSupplier(supplier::get);
        } catch (Exception e) {
            throw e;
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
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
