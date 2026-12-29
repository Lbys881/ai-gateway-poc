package com.example.aigateway.controller;

import com.example.aigateway.common.ApiResponse;
import com.example.aigateway.common.ErrorCode;
import com.example.aigateway.dto.ChatRequest;
import com.example.aigateway.service.audit.AuditLogger;
import com.example.aigateway.service.auth.ApiKeyManager;
import com.example.aigateway.service.pricing.PricingEngine;
import com.example.aigateway.service.provider.OpenAiCompatProvider;
import com.example.aigateway.service.ratelimit.RateLimiter;
import com.example.aigateway.service.router.ModelRouter;
import com.example.aigateway.service.security.BlockedContentException;
import com.example.aigateway.service.security.ContentSecurityFilter;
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
 * "Controller 内部五件事——鉴权 → 限流 → 路由（熔断摘除）→ 熔断保护调用 → 审计日志。
 *  同步和流式复用同一个 URL，靠 request.stream 字段区分。
 *  流式调用不做完整 JSON 审计，只记录调用开始和状态码，避免影响 SSE 转发时延。"
 */
@Slf4j
@RestController
@RequestMapping("/v1")
public class ChatController {

    private final ModelRouter router;
    private final OpenAiCompatProvider provider;
    private final RateLimiter rateLimiter;
    private final AuditLogger auditLogger;
    private final ApiKeyManager apiKeyManager;
    private final PricingEngine pricingEngine;
    private final ContentSecurityFilter contentSecurityFilter;

    public ChatController(ModelRouter router,
                          OpenAiCompatProvider provider,
                          RateLimiter rateLimiter,
                          AuditLogger auditLogger,
                          ApiKeyManager apiKeyManager,
                          PricingEngine pricingEngine,
                          ContentSecurityFilter contentSecurityFilter) {
        this.router = router;
        this.provider = provider;
        this.rateLimiter = rateLimiter;
        this.auditLogger = auditLogger;
        this.apiKeyManager = apiKeyManager;
        this.pricingEngine = pricingEngine;
        this.contentSecurityFilter = contentSecurityFilter;
    }

    /** 同步调用 */
    @PostMapping(value = "/chat/completions",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> chat(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody ChatRequest request) {

        String apiKey = extractApiKey(authHeader);

        // 限流
        if (!rateLimiter.tryAcquire(apiKey)) {
            auditLogger.logCall(apiKey, request.getModel(), "unknown", "chat",
                    0, 0, 0, false, "rate limit");
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body("{\"error\": \"rate limit exceeded\"}");
        }

        // 内容安全：BLOCK 级直接拒绝（403 CONTENT_BLOCKED），WARN 级只告警放行
        checkContentSecurity(apiKey, request, "chat");

        // 路由
        var picked = router.pick(request.getModel());
        request.setStream(false);

        long start = System.currentTimeMillis();
        boolean success = false;
        String errorMsg = null;
        int promptTokens = 0, completionTokens = 0;

        try {
            // provider.chat 内部已做熔断保护，这里不再重复包裹，避免一次调用被熔断器统计两次
            JsonNode resp = provider.chat(picked, request);
            success = true;

            // 从响应里提取 token 数（如果有）
            JsonNode usage = resp.get("usage");
            if (usage != null) {
                promptTokens = usage.path("prompt_tokens").asInt(0);
                completionTokens = usage.path("completion_tokens").asInt(0);
            }

            long cost = System.currentTimeMillis() - start;
            log.info("[chat] model={} provider={} cost={}ms tokens={}+{}",
                    request.getModel(), picked.getName(), cost, promptTokens, completionTokens);

            // 计费：按 token 扣减余额；匿名调用（keyId<=0）不扣费、不查库；余额不足返回 402
            int keyId = 0;
            if (!"anonymous".equals(apiKey)) {
                ApiKeyManager.ApiKeyRecord keyRecord = apiKeyManager.verify(apiKey);
                if (keyRecord != null) keyId = keyRecord.id();
            }
            if (!pricingEngine.charge(keyId, request.getModel(), promptTokens, completionTokens)) {
                success = false;
                errorMsg = "insufficient balance";
                return ResponseEntity.status(HttpStatus.PAYMENT_REQUIRED)
                        .body(ApiResponse.error(ErrorCode.INSUFFICIENT_BALANCE));
            }
            return ResponseEntity.ok(resp.toString());
        } catch (Exception e) {
            errorMsg = e.getMessage();
            log.error("[chat] error: {}", errorMsg, e);
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                    .body("{\"error\": \"" + errorMsg + "\"}");
        } finally {
            long cost = System.currentTimeMillis() - start;
            auditLogger.logCall(apiKey, request.getModel(), picked.getName(), "chat",
                    promptTokens, completionTokens, cost, success, errorMsg);
        }
    }

    /** SSE 流式 */
    @PostMapping(value = "/chat/completions",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody ChatRequest request) {

        String apiKey = extractApiKey(authHeader);

        // 限流
        if (!rateLimiter.tryAcquire(apiKey)) {
            SseEmitter emitter = new SseEmitter();
            try {
                emitter.send(SseEmitter.event().data("{\"error\":\"rate limit exceeded\"}"));
                emitter.complete();
            } catch (Exception ignored) {}
            auditLogger.logCall(apiKey, request.getModel(), "unknown", "stream",
                    0, 0, 0, false, "rate limit");
            return emitter;
        }

        // 内容安全：BLOCK 级直接拒绝（403 CONTENT_BLOCKED），WARN 级只告警放行
        checkContentSecurity(apiKey, request, "stream");

        var picked = router.pick(request.getModel());
        long timeoutMs = 180_000L;

        long start = System.currentTimeMillis();
        auditLogger.logCall(apiKey, request.getModel(), picked.getName(), "stream",
                0, 0, 0, true, null);

        try {
            return provider.stream(picked, request, timeoutMs);
        } catch (Exception e) {
            log.error("[stream] error: {}", e.getMessage(), e);
            // 熔断失败标记
            return fallbackOnStreamError(e, picked.getName());
        }
    }

    /** 流式失败时降级返回 */
    private SseEmitter fallbackOnStreamError(Exception e, String providerName) {
        SseEmitter emitter = new SseEmitter();
        try {
            emitter.send(SseEmitter.event().data("{\"error\":\"" + e.getMessage() + "\"}"));
            emitter.complete();
        } catch (Exception ignored) {}
        log.error("[stream] provider={} error: {}", providerName, e.getMessage());
        return emitter;
    }

    /** 遍历请求消息做内容安全检查：命中 BLOCK 关键词抛异常（全局异常处理器转 403 + 错误码） */
    private void checkContentSecurity(String apiKey, ChatRequest request, String type) {
        if (request.getMessages() == null) return;
        for (ChatRequest.Message m : request.getMessages()) {
            Object content = m.getContent();
            if (content == null) continue;
            String text = content instanceof String s ? s : content.toString();
            ContentSecurityFilter.SecurityResult sr = contentSecurityFilter.check(text);
            if (sr.level() == ContentSecurityFilter.SecurityLevel.BLOCK) {
                String kw = sr.matchedKeywords() != null && !sr.matchedKeywords().isEmpty()
                        ? sr.matchedKeywords().get(0) : "blocked";
                auditLogger.logCall(apiKey, request.getModel(), "unknown", type,
                        0, 0, 0, false, "content blocked: " + kw);
                throw new BlockedContentException(kw, sr.level());
            }
        }
    }

    private String extractApiKey(String authHeader) {
        if (authHeader != null && authHeader.startsWith("Bearer ")) {
            return authHeader.substring(7);
        }
        return "anonymous";
    }
}
