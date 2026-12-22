package com.example.aigateway.service.monitoring;

import io.micrometer.core.instrument.*;
import io.micrometer.core.instrument.binder.jvm.JvmMemoryMetrics;
import io.micrometer.core.instrument.binder.jvm.JvmThreadMetrics;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * Micrometer 指标埋点 - 暴露给 Prometheus 抓取
 *
 * 面试话术:
 * "每个 Provider 维护三个核心指标：call_total（计数器）、call_latency（直方图）、
 *  call_error（错误率）。JVM 指标自动绑定（堆内存、线程数、GC）。
 *  Grafana 看板直接查 `ai_gateway_provider_call_total{provider=\"deepseek\"}` 看调用量。"
 */
@Slf4j
@Component
public class GatewayMetrics {

    private final MeterRegistry registry;

    public GatewayMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    @PostConstruct
    public void init() {
        // JVM 自动绑定
        new JvmMemoryMetrics().bindTo(registry);
        new JvmThreadMetrics().bindTo(registry);

        log.info("[metrics] initialized, registrations: {}", registry.getMeters().size());
    }

    /** 记录一次调用完成 */
    public void recordCall(String provider, String model, String endpoint,
                           long costMs, boolean success, int totalTokens) {
        // 调用计数
        Counter.builder("ai_gateway_call_total")
                .tag("provider", provider)
                .tag("model", model)
                .tag("endpoint", endpoint)
                .tag("status", success ? "success" : "error")
                .register(registry)
                .increment();

        // 耗时直方图
        Timer.builder("ai_gateway_call_latency")
                .tag("provider", provider)
                .tag("model", model)
                .tag("endpoint", endpoint)
                .publishPercentiles(0.5, 0.9, 0.95, 0.99)
                .publishPercentileHistogram()
                .register(registry)
                .record(costMs, java.util.concurrent.TimeUnit.MILLISECONDS);

        // Token 消耗
        DistributionSummary.builder("ai_gateway_token_usage")
                .tag("provider", provider)
                .tag("model", model)
                .baseUnit("tokens")
                .publishPercentiles(0.5, 0.9, 0.95, 0.99)
                .register(registry)
                .record(totalTokens);
    }

    /** 熔断状态变化 */
    public void recordCircuitBreakerState(String provider, String newState) {
        Counter.builder("ai_gateway_circuitbreaker_state_transition_total")
                .tag("provider", provider)
                .tag("state", newState)
                .register(registry)
                .increment();

        // Gauge 记录当前状态
        Gauge.builder("ai_gateway_circuitbreaker_open", provider,
                p -> "OPEN".equals(newState) ? 1 : 0)
                .register(registry);
    }

    /** 限流命中 */
    public void recordRateLimit(String apiKey) {
        Counter.builder("ai_gateway_ratelimit_rejected_total")
                .tag("key", apiKey)
                .register(registry)
                .increment();
    }

    /** RAG 检索相关 */
    public void recordRagRetrieve(String embeddingModel, int resultsCount, int totalVectors, long costMs) {
        Timer.builder("ai_gateway_rag_retrieve_latency")
                .tag("model", embeddingModel)
                .tag("results", String.valueOf(resultsCount))
                .register(registry)
                .record(costMs, java.util.concurrent.TimeUnit.MILLISECONDS);

        Gauge.builder("ai_gateway_rag_vectors_total",
                () -> totalVectors)
                .register(registry);
    }

    /** 会话统计 */
    public void recordConversationCount(int activeCount) {
        Gauge.builder("ai_gateway_conversation_active_total",
                () -> activeCount)
                .register(registry);
    }
}
