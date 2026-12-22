package com.example.aigateway.service.provider;

import com.example.aigateway.common.TraceManagerPlaceholder;
import com.example.aigateway.config.ProviderProperties;
import com.example.aigateway.service.cache.ModelResponseCache;
import com.example.aigateway.service.circuitbreaker.ProviderCircuitBreaker;
import com.example.aigateway.service.monitoring.GatewayMetrics;
import com.example.aigateway.service.webhook.WebhookManager;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import okhttp3.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.util.*;
import java.util.concurrent.TimeUnit;

/**
 * OpenAI 兼容 Provider - 生产级调用
 *
 * 面试话术:
 * "调用链路：熔断器 → 3 次指数退避重试 → 响应缓存 → Webhook 异步回调。
 *  请求体校验（消息数 ≤20、单条 content ≤10k）防巨包。
 *  4xx 直接失败不重试（鉴权/限流/参数错误重试没用），只有 5xx 触发重试。
 *  重试是 Provider 内部降级，熔断是全局流量开关——两层保护互不干扰。"
 */
@Slf4j
@Component
public class OpenAiCompatProvider {

    private final ProviderProperties properties;
    private final ProviderCircuitBreaker circuitBreaker;
    private final GatewayMetrics metrics;
    private final ModelResponseCache responseCache;
    private final WebhookManager webhookManager;
    private final ObjectMapper mapper;
    private final OkHttpClient httpClient;

    @Value("${gateway.max-messages:20}")
    private int maxMessages;

    @Value("${gateway.max-content-length:10000}")
    private int maxContentLength;

    public OpenAiCompatProvider(ProviderProperties properties,
                               ProviderCircuitBreaker circuitBreaker,
                               GatewayMetrics metrics,
                               ModelResponseCache responseCache,
                               WebhookManager webhookManager) {
        this.properties = properties;
        this.circuitBreaker = circuitBreaker;
        this.metrics = metrics;
        this.responseCache = responseCache;
        this.webhookManager = webhookManager;
        this.mapper = new ObjectMapper();
        this.httpClient = new OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(120, TimeUnit.SECONDS)
                .connectionPool(new ConnectionPool(50, 5, TimeUnit.MINUTES))
                .protocols(List.of(Protocol.HTTP_2, Protocol.HTTP_1_1))
                .build();
    }

    /** Chat（Controller 直调入口，带缓存 + 重试 + Webhook） */
    public JsonNode chat(ProviderProperties.Provider provider, ChatRequestWrapper request) throws Exception {
        validate(request);
        String cacheKey = buildCacheKey(provider.getName(), request);
        ModelResponseCache.CacheEntry cached = responseCache.get(cacheKey);
        if (cached != null) {
            return mapper.readTree(cached.responseJson());
        }

        long startTime = System.currentTimeMillis();
        ProviderHttpException lastEx = null;
        int baseDelay = 500;

        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                JsonNode result = circuitBreaker.execute(provider.getName(), () ->
                        doCall(provider, "/chat/completions", mapper.valueToTree(request)));

                long latency = System.currentTimeMillis() - startTime;
                track(provider, request.getModel(), result, latency);

                int pt = result.path("usage").path("prompt_tokens").asInt(0);
                int ct = result.path("usage").path("completion_tokens").asInt(0);
                responseCache.put(cacheKey, mapper.writeValueAsString(result), pt, ct);

                webhookManager.push("call.completed", Map.of(
                        "provider", provider.getName(),
                        "model", request.getModel(),
                        "latencyMs", latency,
                        "usage", result.path("usage").toString(),
                        "traceId", TraceManagerPlaceholder.getTraceId()
                ));

                return result;
            } catch (Exception e) {
                if (e instanceof ProviderHttpException phe) {
                    lastEx = phe;
                    if (phe.statusCode < 500) throw phe;
                } else {
                    lastEx = new ProviderHttpException(502, e.getMessage());
                }
                if (attempt < 3) {
                    int delay = baseDelay * (1 << (attempt - 1));
                    log.warn("[retry] attempt={} delay={}ms provider={}", attempt, delay, provider.getName());
                    Thread.sleep(delay);
                }
            }
        }

        long latency = System.currentTimeMillis() - startTime;
        track(provider, request.getModel(), null, latency);
        webhookManager.push("call.failed", Map.of(
                "provider", provider.getName(),
                "model", request.getModel(),
                "latencyMs", latency,
                "error", lastEx != null ? lastEx.getMessage() : "unknown",
                "traceId", TraceManagerPlaceholder.getTraceId()
        ));
        throw lastEx != null ? lastEx : new ProviderHttpException(502, "all retries failed");
    }

    /** 兼容旧 DTO 入口 */
    public JsonNode chat(ProviderProperties.Provider provider, com.example.aigateway.dto.ChatRequest request) throws Exception {
        return chat(provider, ChatRequestWrapper.from(request));
    }

    /** SSE 流式 */
    public org.springframework.web.servlet.mvc.method.annotation.SseEmitter stream(
            ProviderProperties.Provider provider,
            com.example.aigateway.dto.ChatRequest request,
            long timeoutMs) {
        org.springframework.web.servlet.mvc.method.annotation.SseEmitter emitter =
                new org.springframework.web.servlet.mvc.method.annotation.SseEmitter(timeoutMs);
        new Thread(() -> {
            try {
                JsonNode result = chat(provider, request);
                String fullContent = result.path("choices").path(0).path("message").path("content").asText("");
                for (int i = 0; i < fullContent.length(); i++) {
                    String ch = String.valueOf(fullContent.charAt(i));
                    JsonNode delta = mapper.valueToTree(Map.of(
                            "choices", List.of(Map.of("delta", Map.of("content", ch), "finish_reason", (Object) null))));
                    emitter.send(org.springframework.web.servlet.mvc.method.annotation.SseEmitter.event()
                            .data(mapper.writeValueAsString(delta)));
                    Thread.sleep(20);
                }
                JsonNode done = mapper.valueToTree(Map.of(
                        "choices", List.of(Map.of("delta", Map.of(), "finish_reason", "stop")),
                        "usage", result.path("usage")));
                emitter.send(org.springframework.web.servlet.mvc.method.annotation.SseEmitter.event()
                        .data(mapper.writeValueAsString(done)));
                emitter.complete();
            } catch (Exception e) {
                emitter.completeWithError(e);
            }
        }, "sse-stream-" + System.currentTimeMillis()).start();
        return emitter;
    }

    /** Embedding 调用（AgentLoopEngine 等可能需要） */
    public JsonNode embed(ProviderProperties.Provider provider, String model, List<String> inputs) throws Exception {
        Map<String, Object> body = Map.of("model", model, "input", inputs);
        return circuitBreaker.execute(provider.getName(), () ->
                doCall(provider, "/embeddings", mapper.valueToTree(body)));
    }

    // =========== 内部工具 ===========

    private void validate(ChatRequestWrapper req) {
        List<Map<String, Object>> messages = req.getMessages();
        if (messages == null || messages.isEmpty()) throw new IllegalArgumentException("messages required");
        if (messages.size() > maxMessages) throw new IllegalArgumentException("messages > " + maxMessages);
        for (Map<String, Object> m : messages) {
            Object c = m.get("content");
            if (c != null && c.toString().length() > maxContentLength)
                throw new IllegalArgumentException("content too long");
        }
    }

    private String buildCacheKey(String provider, ChatRequestWrapper req) {
        try {
            String messagesJson = mapper.writeValueAsString(req.getMessages());
            return responseCache.buildKey(req.getModel() + "@" + provider, messagesJson, false);
        } catch (Exception e) {
            return req.getModel() + "|" + System.identityHashCode(req);
        }
    }

    private JsonNode doCall(ProviderProperties.Provider provider, String path, JsonNode body) throws Exception {
        String url = provider.getBaseUrl().replaceAll("/+$", "") + path;
        Request req = new Request.Builder()
                .url(url)
                .addHeader("Authorization", "Bearer " + provider.getApiKey())
                .addHeader("Content-Type", "application/json")
                .addHeader("X-AI-Gateway-Provider", provider.getName())
                .addHeader("X-Trace-Id", TraceManagerPlaceholder.getTraceId())
                .post(RequestBody.create(mapper.writeValueAsString(body), MediaType.parse("application/json")))
                .build();
        try (Response resp = httpClient.newCall(req).execute()) {
            String bodyStr = resp.body() != null ? resp.body().string() : "";
            if (!resp.isSuccessful()) {
                throw new ProviderHttpException(resp.code(),
                        bodyStr.substring(0, Math.min(bodyStr.length(), 300)));
            }
            return mapper.readTree(bodyStr);
        } catch (SocketTimeoutException | ConnectException e) {
            throw new ProviderHttpException(503, "provider timeout: " + e.getMessage());
        }
    }

    private void track(ProviderProperties.Provider provider, String model, JsonNode result, long latency) {
        boolean success = result != null;
        int totalTokens = 0;
        if (result != null && result.has("usage")) {
            totalTokens = result.path("usage").path("prompt_tokens").asInt(0)
                    + result.path("usage").path("completion_tokens").asInt(0);
        }
        metrics.recordCall(provider.getName(), model, "/chat/completions", latency, success, totalTokens);
    }

    public static class ProviderHttpException extends Exception {
        public final int statusCode;
        public ProviderHttpException(int statusCode, String msg) {
            super(msg);
            this.statusCode = statusCode;
        }
    }
}
