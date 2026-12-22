package com.example.aigateway.controller;

import com.example.aigateway.common.ApiResponse;
import com.example.aigateway.service.health.ProviderHealthChecker;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.*;

/**
 * Version / 启动检查 / ready 端点
 */
@Slf4j
@RestController
@RequestMapping("/v1")
public class VersionController {

    @Value("${app.version:0.1.0}")
    private String version;

    @Value("${app.build-time:2026-12-21}")
    private String buildTime;

    private final ProviderHealthChecker healthChecker;

    public VersionController(ProviderHealthChecker healthChecker) {
        this.healthChecker = healthChecker;
    }

    /** 版本信息 */
    @GetMapping("/version")
    public ResponseEntity<ApiResponse<Object>> version() {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("version", version);
        info.put("buildTime", buildTime);
        info.put("springBoot", "3.2.5");
        info.put("java", "17");
        info.put("uptimeMs", System.currentTimeMillis());
        info.put("timestamp", Instant.now().toString());
        return ResponseEntity.ok(ApiResponse.ok(info));
    }

    /** Ready 检查（所有 Provider 至少有一个健康） */
    @GetMapping("/ready")
    public ResponseEntity<ApiResponse<Object>> ready() {
        Map<String, Object> health = healthChecker.allStatus();
        boolean anyHealthy = health.values().stream()
                .filter(Map.class::isInstance)
                .map(m -> ((Map<?, ?>) m).get("status"))
                .anyMatch("HEALTHY"::equals);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("version", version);
        result.put("status", anyHealthy ? "READY" : "DEGRADED");
        result.put("providers", health);
        result.put("timestamp", Instant.now().toString());

        if (anyHealthy) {
            return ResponseEntity.ok(ApiResponse.ok(result));
        } else {
            return ResponseEntity.status(503).body(ApiResponse.ok(result));
        }
    }

    /** Live（进程活着就行） */
    @GetMapping("/live")
    public ResponseEntity<ApiResponse<Object>> live() {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("status", "LIVE");
        info.put("jvm", Map.of(
                "heapMB", Runtime.getRuntime().maxMemory() / 1024 / 1024,
                "cores", Runtime.getRuntime().availableProcessors(),
                "threadCount", Thread.activeCount()
        ));
        return ResponseEntity.ok(ApiResponse.ok(info));
    }
}
