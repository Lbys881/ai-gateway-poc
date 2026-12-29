package com.example.aigateway.controller;

import com.example.aigateway.common.ApiResponse;
import com.example.aigateway.common.ErrorCode;
import com.example.aigateway.service.cache.ModelResponseCache;
import com.example.aigateway.service.circuitbreaker.ProviderCircuitBreaker;
import com.example.aigateway.service.rag.VectorStore;
import com.example.aigateway.service.ratelimit.RateLimiter;
import com.example.aigateway.service.vector.HnswIndex;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 运行时热更新接口 - 动态调限流/熔断参数，不用重启
 *
 * 面试话术:
 * "线上紧急：某 Key 被恶意刷到 50 QPS，从管理后台 POST 这里把 QPS 调到 5，
 *  立即生效。或者熔断窗口从 20 改成 10，不用重启服务。
 *  这种热更新接口只有网关级服务才需要——
 *  因为网关是流量入口，改配置的时效性要求很高。"
 */
@Slf4j
@RestController
@RequestMapping("/v1/admin/runtime")
public class RuntimeConfigController {

    private final RateLimiter rateLimiter;
    private final HnswIndex hnswIndex;
    private final ProviderCircuitBreaker circuitBreaker;
    private final ModelResponseCache responseCache;
    private final VectorStore vectorStore;

    public RuntimeConfigController(RateLimiter rateLimiter,
                                   HnswIndex hnswIndex,
                                   ProviderCircuitBreaker circuitBreaker,
                                   ModelResponseCache responseCache,
                                   VectorStore vectorStore) {
        this.rateLimiter = rateLimiter;
        this.hnswIndex = hnswIndex;
        this.circuitBreaker = circuitBreaker;
        this.responseCache = responseCache;
        this.vectorStore = vectorStore;
    }

    /** 限流热更新 - 不传 apiKey 改全局默认，传 apiKey 则按 Key 单独覆盖 */
    @PutMapping("/ratelimit")
    public ResponseEntity<ApiResponse<Object>> updateRateLimit(@RequestBody Map<String, Object> body) {
        String key = (String) body.get("apiKey");
        Integer qps = (Integer) body.get("qps");
        Integer burstCapacity = (Integer) body.get("burstCapacity");

        Map<String, Object> result = new LinkedHashMap<>();
        if (qps != null) {
            if (key == null) rateLimiter.setDefaultQps(qps);
            else rateLimiter.setQps(key, qps);
            result.put("qps", qps);
        }
        if (burstCapacity != null) {
            if (key == null) rateLimiter.setDefaultBurstCapacity(burstCapacity);
            else rateLimiter.setBurstCapacity(key, burstCapacity);
            result.put("burstCapacity", burstCapacity);
        }
        log.warn("[runtime] ratelimit updated key={} => {}", key == null ? "<global>" : key, result);
        return ResponseEntity.ok(ApiResponse.ok(Map.of("updated", true, "config", result)));
    }

    /** 熔断热更新 - 改窗口大小/失败率阈值/开路等待时间，重建 Registry 立即生效 */
    @PutMapping("/circuitbreaker")
    public ResponseEntity<ApiResponse<Object>> updateCircuitBreaker(@RequestBody Map<String, Object> body) {
        Integer slidingWindow = (Integer) body.get("slidingWindowSize");
        Integer failureRate = (Integer) body.get("failureRateThreshold");
        Number waitOpen = (Number) body.get("waitDurationInOpenMs");

        ProviderCircuitBreaker.Config current = circuitBreaker.currentConfig();
        int sw = slidingWindow != null ? slidingWindow : current.slidingWindowSize();
        int fr = failureRate != null ? failureRate : current.failureRateThreshold();
        long wd = waitOpen != null ? waitOpen.longValue() : current.waitDurationInOpenMs();
        circuitBreaker.refresh(sw, fr, wd);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("slidingWindowSize", sw);
        result.put("failureRateThreshold", fr);
        result.put("waitDurationInOpenMs", wd);
        return ResponseEntity.ok(ApiResponse.ok(Map.of("updated", true, "config", result)));
    }

    /** 清除响应缓存 */
    @DeleteMapping("/cache/response")
    public ResponseEntity<ApiResponse<Object>> clearResponseCache() {
        responseCache.clear();
        return ResponseEntity.ok(ApiResponse.ok(Map.of("cleared", true)));
    }

    /** 清除向量存储（危险！） */
    @DeleteMapping("/cache/vector")
    public ResponseEntity<ApiResponse<Object>> clearVectorCache(
            @RequestHeader("X-Force-Clear") String force) {
        if (!"confirm".equalsIgnoreCase(force)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(ApiResponse.error(ErrorCode.PARAM_INVALID,
                            "header X-Force-Clear: confirm required"));
        }
        int cleared = vectorStore.size();
        vectorStore.clear();
        hnswIndex.clear();
        log.warn("[runtime] vector cache CLEARED by operator, docs={}", cleared);
        return ResponseEntity.ok(ApiResponse.ok(Map.of("cleared", true, "docs", cleared)));
    }

    /** 系统信息（运行时） */
    @GetMapping("/system")
    public ResponseEntity<ApiResponse<Object>> systemInfo() {
        Map<String, Object> info = new LinkedHashMap<>();
        Runtime rt = Runtime.getRuntime();
        info.put("jvm", Map.of(
                "maxMemoryMB", rt.maxMemory() / 1024 / 1024,
                "totalMemoryMB", rt.totalMemory() / 1024 / 1024,
                "freeMemoryMB", rt.freeMemory() / 1024 / 1024,
                "availableProcessors", rt.availableProcessors()
        ));
        info.put("hnswIndexSize", hnswIndex.size());
        info.put("threadCount", Thread.activeCount());
        info.put("uptimeMs", System.currentTimeMillis());

        return ResponseEntity.ok(ApiResponse.ok(info));
    }
}
