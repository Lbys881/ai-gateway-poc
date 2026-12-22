package com.example.aigateway.controller;

import com.example.aigateway.common.ApiResponse;
import com.example.aigateway.service.health.ProviderHealthChecker;
import com.example.aigateway.service.health.ProviderHealthChecker.HealthStatus;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Provider 健康状态查询端点
 *
 * 面试话术:
 * "Provider 健康和熔断是独立的两层保护：
 *  熔断是流量维度（调用才触发），探活是时间维度（定时 ping）。
 *  /v1/admin/health 返回每个 Provider 的健康率 + 状态（HEALTHY/DEGRADED/UNHEALTHY）。
 *  Router 选 Provider 时两个都要过——健康检查 + 熔断检查都过才选。"
 */
@Slf4j
@RestController
@RequestMapping("/v1/admin")
public class ProviderHealthController {

    private final ProviderHealthChecker healthChecker;

    public ProviderHealthController(ProviderHealthChecker healthChecker) {
        this.healthChecker = healthChecker;
    }

    /** 全部 Provider 健康状态 */
    @GetMapping("/health")
    public ResponseEntity<ApiResponse<Object>> all() {
        return ResponseEntity.ok(ApiResponse.ok(healthChecker.allStatus()));
    }

    /** 单个 Provider 健康状态 */
    @GetMapping("/health/{providerName}")
    public ResponseEntity<ApiResponse<Object>> one(@PathVariable String providerName) {
        HealthStatus status = healthChecker.getStatus(providerName);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("provider", providerName);
        result.put("status", status.name());
        result.put("healthy", healthChecker.isHealthy(providerName));
        return ResponseEntity.ok(ApiResponse.ok(result));
    }
}
