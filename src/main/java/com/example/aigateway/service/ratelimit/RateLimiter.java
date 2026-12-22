package com.example.aigateway.service.ratelimit;

import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.Refill;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 限流 - 每个 API Key 一个独立的令牌桶
 *
 * 面试话术:
 * "用 Bucket4j 做的进程内限流——key 是 API Key 本身，每个 key 一个独立 Bucket。
 *  单机够用了；多机部署就把 Bucket 状态放 Redis，换成 bucket4j-redis 扩展。
 *  这和我银行网关项目里做的全局限流是同一个思路，只是那里用的是 Sentinel。"
 */
@Slf4j
@Component
public class RateLimiter {

    private final Map<String, Bucket> buckets = new ConcurrentHashMap<>();

    @Value("${ratelimit.enabled:true}")
    private boolean enabled;

    @Value("${ratelimit.default-qps:10}")
    private int defaultQps;

    @Value("${ratelimit.burst-capacity:20}")
    private int burstCapacity;

    /** 尝试获取令牌，返回 true 表示放行 */
    public boolean tryAcquire(String apiKey) {
        if (!enabled) return true;

        Bucket bucket = buckets.computeIfAbsent(apiKey, this::newBucket);
        boolean acquired = bucket.tryConsume(1);

        if (!acquired) {
            log.warn("[ratelimit] apiKey={} exceeded {} QPS", apiKey, defaultQps);
        }
        return acquired;
    }

    private Bucket newBucket(String apiKey) {
        Bandwidth limit = Bandwidth.classic(
                burstCapacity,
                Refill.intervally(defaultQps, Duration.ofSeconds(1))
        );
        return Bucket.builder().addLimit(limit).build();
    }

    /** 热更新 QPS（立即重建 Bucket） */
    public void setQps(String apiKey, int qps) {
        this.burstCapacity = Math.max(burstCapacity, qps * 2); // 桶容量至少 QPS 2 倍
        buckets.put(apiKey, newBucket(apiKey));
        log.warn("[ratelimit] hot-update QPS key={} → {}", apiKey, qps);
    }

    /** 热更新桶容量 */
    public void setBurstCapacity(String apiKey, int capacity) {
        this.burstCapacity = capacity;
        buckets.put(apiKey, newBucket(apiKey));
        log.warn("[ratelimit] hot-update burstCapacity key={} → {}", apiKey, capacity);
    }

    /** 状态 */
    public Map<String, Object> status() {
        Map<String, Object> result = new java.util.LinkedHashMap<>();
        result.put("enabled", enabled);
        result.put("defaultQps", defaultQps);
        result.put("burstCapacity", burstCapacity);
        result.put("registeredKeys", buckets.size());
        return result;
    }
}
