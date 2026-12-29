package com.example.aigateway.service.ratelimit;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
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
 *  桶放在 Caffeine 里，30 分钟无访问自动淘汰，避免 Key 数量无限增长导致内存泄漏。
 *  支持按 Key 单独热更新 QPS（覆盖全局默认值），单机够用了；
 *  多机部署就把 Bucket 状态放 Redis，换成 bucket4j-redis 扩展。
 *  这和我银行网关项目里做的全局限流是同一个思路，只是那里用的是 Sentinel。"
 */
@Slf4j
@Component
public class RateLimiter {

    /** apiKey → 令牌桶；30 分钟无访问自动淘汰 */
    private final Cache<String, Bucket> buckets = Caffeine.newBuilder()
            .expireAfterAccess(Duration.ofMinutes(30))
            .maximumSize(100_000)
            .build();

    /** 按 Key 单独覆盖的限流配置（未配置的 Key 走全局默认值） */
    private final Map<String, Integer> keyQps = new ConcurrentHashMap<>();
    private final Map<String, Integer> keyBurstCapacity = new ConcurrentHashMap<>();

    @Value("${ratelimit.enabled:true}")
    private boolean enabled = true;

    @Value("${ratelimit.default-qps:10}")
    private int defaultQps = 10;

    @Value("${ratelimit.burst-capacity:20}")
    private int burstCapacity = 20;

    /** 尝试获取令牌，返回 true 表示放行 */
    public boolean tryAcquire(String apiKey) {
        if (!enabled) return true;

        Bucket bucket = buckets.get(apiKey, this::newBucket);
        boolean acquired = bucket.tryConsume(1);

        if (!acquired) {
            log.warn("[ratelimit] apiKey={} exceeded {} QPS", apiKey, keyQps.getOrDefault(apiKey, defaultQps));
        }
        return acquired;
    }

    private Bucket newBucket(String apiKey) {
        int qps = Math.max(1, keyQps.getOrDefault(apiKey, defaultQps));
        // 桶容量至少为 QPS，否则 Bandwidth.classic 会因 capacity < refill 抛异常
        int capacity = Math.max(qps, keyBurstCapacity.getOrDefault(apiKey, burstCapacity));
        Bandwidth limit = Bandwidth.classic(capacity, Refill.intervally(qps, Duration.ofSeconds(1)));
        return Bucket.builder().addLimit(limit).build();
    }

    /** 按 Key 热更新 QPS（立即重建该 Key 的 Bucket） */
    public void setQps(String apiKey, int qps) {
        keyQps.put(apiKey, qps);
        buckets.invalidate(apiKey);
        log.warn("[ratelimit] hot-update QPS key={} → {}", apiKey, qps);
    }

    /** 按 Key 热更新桶容量 */
    public void setBurstCapacity(String apiKey, int capacity) {
        keyBurstCapacity.put(apiKey, capacity);
        buckets.invalidate(apiKey);
        log.warn("[ratelimit] hot-update burstCapacity key={} → {}", apiKey, capacity);
    }

    /** 热更新全局默认 QPS（未单独配置的 Key 立即生效） */
    public void setDefaultQps(int qps) {
        this.defaultQps = qps;
        buckets.invalidateAll();
        log.warn("[ratelimit] hot-update defaultQps → {}", qps);
    }

    /** 热更新全局默认桶容量 */
    public void setDefaultBurstCapacity(int capacity) {
        this.burstCapacity = capacity;
        buckets.invalidateAll();
        log.warn("[ratelimit] hot-update defaultBurstCapacity → {}", capacity);
    }

    /** 状态 */
    public Map<String, Object> status() {
        Map<String, Object> result = new java.util.LinkedHashMap<>();
        result.put("enabled", enabled);
        result.put("defaultQps", defaultQps);
        result.put("burstCapacity", burstCapacity);
        result.put("registeredKeys", buckets.estimatedSize());
        result.put("perKeyQps", keyQps);
        return result;
    }
}
