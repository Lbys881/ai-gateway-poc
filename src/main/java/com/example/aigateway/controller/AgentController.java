package com.example.aigateway.controller;

import com.example.aigateway.dto.ChatRequest;
import com.example.aigateway.service.audit.AuditLogger;
import com.example.aigateway.service.circuitbreaker.ProviderCircuitBreaker;
import com.example.aigateway.service.functioncalling.AgentLoopEngine;
import com.example.aigateway.service.functioncalling.FunctionRegistry;
import com.example.aigateway.service.ratelimit.RateLimiter;
import com.example.aigateway.service.router.ModelRouter;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * Agent 端点 - Function Calling 完整支持
 *
 * 面试话术:
 * "Controller 只做三件事：鉴权 → 限流 → 调 AgentLoopEngine。
 *  循环逻辑全部在 Engine 里，Controller 保持薄。
 *  内置天气查询、计算器、时间查询三个 Tool，演示 Function Calling 完整链路。"
 */
@Slf4j
@RestController
@RequestMapping("/v1")
public class AgentController {

    private final AgentLoopEngine engine;
    private final ModelRouter router;
    private final RateLimiter rateLimiter;
    private final AuditLogger auditLogger;
    private final ProviderCircuitBreaker circuitBreaker;
    private final FunctionRegistry functionRegistry;

    public AgentController(AgentLoopEngine engine,
                           ModelRouter router,
                           RateLimiter rateLimiter,
                           AuditLogger auditLogger,
                           ProviderCircuitBreaker circuitBreaker,
                           FunctionRegistry functionRegistry) {
        this.engine = engine;
        this.router = router;
        this.rateLimiter = rateLimiter;
        this.auditLogger = auditLogger;
        this.circuitBreaker = circuitBreaker;
        this.functionRegistry = functionRegistry;
    }

    @PostMapping(value = "/agent/chat",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> agentChat(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody ChatRequest request) {

        String apiKey = extractApiKey(authHeader);

        if (!rateLimiter.tryAcquire(apiKey)) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body("{\"error\": \"rate limit exceeded\"}");
        }

        var picked = router.pick(request.getModel());

        long start = System.currentTimeMillis();
        boolean success = false;
        String errorMsg = null;
        int totalTokens = 0;

        try {
            // 熔断保护
            JsonNode resp = circuitBreaker.execute(picked.getName(),
                    () -> engine.run(picked, request, apiKey));

            success = true;
            JsonNode usage = resp.path("usage");
            totalTokens = usage.path("total_tokens").asInt(0);

            long cost = System.currentTimeMillis() - start;
            log.info("[agent] model={} provider={} cost={}ms tokens={}",
                    request.getModel(), picked.getName(), cost, totalTokens);

            return ResponseEntity.ok(resp.toString());

        } catch (Exception e) {
            errorMsg = e.getMessage();
            log.error("[agent] error: {}", errorMsg, e);
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                    .body("{\"error\": \"" + errorMsg + "\"}");
        } finally {
            long cost = System.currentTimeMillis() - start;
            auditLogger.logCall(apiKey, request.getModel(), picked.getName(), "agent",
                    0, totalTokens, cost, success, errorMsg);
        }
    }

    /** 列出所有可用工具 */
    @GetMapping("/agent/tools")
    public ResponseEntity<?> listTools() {
        return ResponseEntity.ok(Map.of(
                "count", functionRegistry.size(),
                "definitions", functionRegistry.getToolDefinitions()
        ));
    }

    private String extractApiKey(String authHeader) {
        if (authHeader != null && authHeader.startsWith("Bearer ")) {
            return authHeader.substring(7);
        }
        return "anonymous";
    }
}
