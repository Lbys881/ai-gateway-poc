package com.example.aigateway.controller;

import com.example.aigateway.service.audit.AuditLogger;
import com.example.aigateway.service.circuitbreaker.ProviderCircuitBreaker;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.*;

/**
 * 管理看板 API - /v1/admin/*
 *
 * 面试话术:
 * "看板接口分两类——聚合统计（按 Provider/Model/API Key 分组）和熔断状态。
 *  前端单页 HTML + Fetch，零构建，直接浏览器打开。"
 */
@Slf4j
@RestController
@RequestMapping("/v1/admin")
public class AdminController {

    private final AuditLogger auditLogger;
    private final ProviderCircuitBreaker circuitBreaker;

    public AdminController(AuditLogger auditLogger, ProviderCircuitBreaker circuitBreaker) {
        this.auditLogger = auditLogger;
        this.circuitBreaker = circuitBreaker;
    }

    /** 总览 - 今日调用量、Token、Provider 状态 */
    @GetMapping("/overview")
    public ResponseEntity<?> overview() {
        long now = Instant.now().toEpochMilli();
        long oneHourAgo = now - 3600_000L;
        long todayStart = getTodayStartTs();

        // 今日按 provider 分组
        List<Map<String, Object>> byProvider = auditLogger.queryStats("provider", todayStart, now);
        // 今日按 model 分组
        List<Map<String, Object>> byModel = auditLogger.queryStats("model", todayStart, now);
        // 熔断状态
        Map<String, String> cbStates = circuitBreaker.getAllStates();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("totalCalls", auditLogger.totalCalls());
        result.put("totalTokens", auditLogger.totalTokens());
        result.put("byProvider", byProvider);
        result.put("byModel", byModel);
        result.put("circuitBreakerStates", cbStates);
        return ResponseEntity.ok(result);
    }

    /** 自定义维度统计 */
    @GetMapping("/stats")
    public ResponseEntity<?> stats(
            @RequestParam(defaultValue = "provider") String groupBy,
            @RequestParam(defaultValue = "86400000") long timeWindowMs) {

        long now = Instant.now().toEpochMilli();
        long fromTs = now - timeWindowMs;

        List<Map<String, Object>> data = auditLogger.queryStats(groupBy, fromTs, now);
        return ResponseEntity.ok(Map.of("groupBy", groupBy, "windowMs", timeWindowMs, "data", data));
    }

    /** 熔断状态 */
    @GetMapping("/circuit-breakers")
    public ResponseEntity<?> circuitBreakers() {
        return ResponseEntity.ok(circuitBreaker.getAllStates());
    }

    /** 今日零点时间戳 */
    private long getTodayStartTs() {
        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        return cal.getTimeInMillis();
    }
}
