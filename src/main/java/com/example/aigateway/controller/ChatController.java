package com.example.aigateway.controller;

import com.example.aigateway.dto.ChatRequest;
import com.example.aigateway.service.provider.OpenAiCompatProvider;
import com.example.aigateway.service.ratelimit.RateLimiter;
import com.example.aigateway.service.router.ModelRouter;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 统一入口 - /v1/chat/completions (OpenAI 兼容)
 *
 * 面试话术:
 * "这个 Controller 只有一个端点，内部三件事——限流校验 → 模型路由 → 调用 provider。
 *  流式和非流式复用同一个 URL，靠 request.stream 字段区分。
 *  鉴权用 Authorization header，跟 OpenAI 协议一致，上层应用零改动。"
 */
@Slf4j
@RestController
@RequestMapping("/v1")
public class ChatController {

    private final ModelRouter router;
    private final OpenAiCompatProvider provider;
    private final RateLimiter rateLimiter;

    public ChatController(ModelRouter router,
                          OpenAiCompatProvider provider,
                          RateLimiter rateLimiter) {
        this.router = router;
        this.provider = provider;
        this.rateLimiter = rateLimiter;
    }

    /** 同步调用 */
    @PostMapping(value = "/chat/completions",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> chat(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody ChatRequest request) {

        // 1. 鉴权 (Day 5 完善，暂时放行)
        String apiKey = extractApiKey(authHeader);

        // 2. 限流
        if (!rateLimiter.tryAcquire(apiKey)) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body("{\"error\": \"rate limit exceeded\"}");
        }

        // 3. 路由 + 调用
        long start = System.currentTimeMillis();
        try {
            var picked = router.pick(request.getModel());
            request.setStream(false);  // 确保非流式
            JsonNode resp = provider.chat(picked, request);
            long cost = System.currentTimeMillis() - start;
            log.info("[chat] model={} provider={} cost={}ms", request.getModel(), picked.getName(), cost);
            return ResponseEntity.ok(resp.toString());
        } catch (Exception e) {
            log.error("[chat] error: {}", e.getMessage(), e);
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                    .body("{\"error\": \"" + e.getMessage() + "\"}");
        }
    }

    /** SSE 流式 */
    @PostMapping(value = "/chat/completions",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody ChatRequest request) throws Exception {

        String apiKey = extractApiKey(authHeader);

        if (!rateLimiter.tryAcquire(apiKey)) {
            SseEmitter emitter = new SseEmitter();
            emitter.send(SseEmitter.event().data("{\"error\":\"rate limit exceeded\"}"));
            emitter.complete();
            return emitter;
        }

        var picked = router.pick(request.getModel());
        long timeoutMs = 180_000L; // 3 分钟超时
        return provider.stream(picked, request, timeoutMs);
    }

    private String extractApiKey(String authHeader) {
        if (authHeader != null && authHeader.startsWith("Bearer ")) {
            return authHeader.substring(7);
        }
        return "anonymous";
    }
}
