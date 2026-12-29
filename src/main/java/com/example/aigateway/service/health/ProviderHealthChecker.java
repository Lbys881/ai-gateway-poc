package com.example.aigateway.service.health;

import com.example.aigateway.config.ProviderProperties;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import okhttp3.*;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Provider 健康探活 - 定时 ping 上游端点 + 自动摘除不健康节点
 *
 * 面试话术:
 * "每个 Provider 存一个健康状态枚举（HEALTHY / DEGRADED / UNHEALTHY）。
 *  定时任务每 30 秒打 `/v1/models` 端点，统计最近 5 次探活结果：
 *  - 连续 0-1 次失败 → HEALTHY
 *  - 2-3 次失败 → DEGRADED（熔断即将触发预警）
 *  - 4-5 次失败 → UNHEALTHY（Router 自动跳过）
 *  这个状态和 Resilience4j 熔断状态机是独立的两层保护。
 *  熔断是流量维度（调用才触发），探活是时间维度（不调也能发现挂了）。"
 */
@Slf4j
@Component
@EnableScheduling
public class ProviderHealthChecker {

    public enum HealthStatus { HEALTHY, DEGRADED, UNHEALTHY, UNKNOWN }

    private final ProviderProperties properties;
    private final OkHttpClient httpClient;

    /** providerName → 最近 N 次探活结果（true=成功） */
    private final Map<String, CircularList> healthHistory = new ConcurrentHashMap<>();
    /** providerName → HealthStatus */
    private final Map<String, HealthStatus> statusMap = new ConcurrentHashMap<>();

    private static final int HISTORY_SIZE = 5;
    private static final int DEGRADED_THRESHOLD = 3;    // 5 次里 ≥3 次失败 → DEGRADED
    private static final int UNHEALTHY_THRESHOLD = 4;   // ≥4 次失败 → UNHEALTHY

    public ProviderHealthChecker(ProviderProperties properties) {
        this.properties = properties;
        this.httpClient = new OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(5, TimeUnit.SECONDS)
                .build();
    }

    @PostConstruct
    public void init() {
        // 初始状态全 UNKNOWN
        for (ProviderProperties.Provider p : properties.getProviders()) {
            statusMap.put(p.getName(), HealthStatus.UNKNOWN);
            healthHistory.put(p.getName(), new CircularList(HISTORY_SIZE));
        }
        log.info("[health] initialized, monitoring {} providers", properties.getProviders().size());
        // 立即跑一次
        pingAll();
    }

    /** 每 30 秒探活一次 */
    @Scheduled(fixedDelay = 30_000, initialDelay = 5_000)
    public void pingAll() {
        for (ProviderProperties.Provider p : properties.getProviders()) {
            if (!p.isEnabled()) continue;   // 禁用的 Provider 不探活，避免日志里一直 UNHEALTHY
            pingOne(p);
        }
    }

    private void pingOne(ProviderProperties.Provider provider) {
        String url = provider.getBaseUrl() + "/v1/models";
        Request req = new Request.Builder()
                .url(url)
                .addHeader("Authorization", "Bearer " + provider.getApiKey())
                .get()
                .build();

        boolean success;
        try (Response resp = httpClient.newCall(req).execute()) {
            success = resp.isSuccessful();
        } catch (Exception e) {
            success = false;
        }

        CircularList history = healthHistory.computeIfAbsent(provider.getName(),
                k -> new CircularList(HISTORY_SIZE));
        history.add(success);

        // 计算状态
        int failCount = HISTORY_SIZE - history.trueCount();
        HealthStatus newStatus;
        if (failCount >= UNHEALTHY_THRESHOLD) newStatus = HealthStatus.UNHEALTHY;
        else if (failCount >= DEGRADED_THRESHOLD) newStatus = HealthStatus.DEGRADED;
        else newStatus = HealthStatus.HEALTHY;

        HealthStatus oldStatus = statusMap.put(provider.getName(), newStatus);
        if (oldStatus != newStatus) {
            log.warn("[health] provider={} {} → {} (failCount={}/{})",
                    provider.getName(), oldStatus, newStatus, failCount, HISTORY_SIZE);
        } else {
            log.debug("[health] provider={} status={}, failCount={}/{}",
                    provider.getName(), newStatus, failCount, HISTORY_SIZE);
        }
    }

    /** 查询单个 Provider 状态 */
    public HealthStatus getStatus(String providerName) {
        return statusMap.getOrDefault(providerName, HealthStatus.UNKNOWN);
    }

    /** 是否健康（Router 决定要不要用这个 Provider） */
    public boolean isHealthy(String providerName) {
        HealthStatus s = getStatus(providerName);
        return s != HealthStatus.UNHEALTHY;
    }

    /** 全部状态 */
    public Map<String, Object> allStatus() {
        Map<String, Object> result = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, HealthStatus> e : statusMap.entrySet()) {
            Map<String, Object> one = new java.util.LinkedHashMap<>();
            one.put("status", e.getValue().name());
            one.put("healthRatio", healthHistory.getOrDefault(e.getKey(), new CircularList(HISTORY_SIZE)).trueCount() * 20 + "%");
            result.put(e.getKey(), one);
        }
        return result;
    }

    /** 固定大小环形列表（存最近 N 次 boolean） */
    private static class CircularList {
        private final boolean[] data;
        private final AtomicInteger idx = new AtomicInteger(0);

        CircularList(int size) { this.data = new boolean[size]; }

        synchronized void add(boolean v) {
            data[idx.getAndIncrement() % data.length] = v;
            idx.set(idx.get() % data.length);
        }

        synchronized int trueCount() {
            int c = 0;
            for (boolean b : data) if (b) c++;
            return c;
        }
    }
}
