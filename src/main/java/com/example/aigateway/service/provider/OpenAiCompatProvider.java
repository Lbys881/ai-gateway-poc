package com.example.aigateway.service.provider;

import com.example.aigateway.common.TraceManagerPlaceholder;
import com.example.aigateway.config.ProviderProperties;
import com.example.aigateway.service.cache.ModelResponseCache;
import com.example.aigateway.service.circuitbreaker.ProviderCircuitBreaker;
import com.example.aigateway.service.monitoring.GatewayMetrics;
import com.example.aigateway.service.webhook.WebhookManager;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import okhttp3.*;
import okio.BufferedSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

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
    /** SSE 流式转发线程池：每个连接占用一个线程阻塞读上游，池大小即最大并发流数 */
    private final ExecutorService sseExecutor;
    /** SSE 心跳调度器：每 15s 发一条注释行保活 */
    private final ScheduledExecutorService heartbeatScheduler;
    private static final AtomicInteger SSE_THREAD_SEQ = new AtomicInteger(1);
    private static final long SSE_HEARTBEAT_INTERVAL_SECONDS = 15;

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
        this.sseExecutor = Executors.newFixedThreadPool(64, r -> {
            Thread t = new Thread(r, "sse-stream-" + SSE_THREAD_SEQ.getAndIncrement());
            t.setDaemon(true);
            return t;
        });
        this.heartbeatScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "sse-heartbeat");
            t.setDaemon(true);
            return t;
        });
    }

    @PreDestroy
    public void shutdown() {
        sseExecutor.shutdownNow();
        heartbeatScheduler.shutdownNow();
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
                if (e instanceof io.github.resilience4j.circuitbreaker.CallNotPermittedException) {
                    throw e;   // 熔断 OPEN，重试没有意义，直接失败
                }
                if (e instanceof ProviderHttpException phe) {
                    lastEx = phe;
                    if (phe.statusCode < 500) throw phe;   // 4xx 不重试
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

    /**
     * SSE 真流式：OkHttp 逐行读上游 SSE 流，拿到一行 data 就转发一行，不缓存完整响应。
     * 15s 发一条 SSE 注释行（:ping）保活；客户端断开时取消上游 Call，避免线程泄漏。
     */
    public org.springframework.web.servlet.mvc.method.annotation.SseEmitter stream(
            ProviderProperties.Provider provider,
            com.example.aigateway.dto.ChatRequest request,
            long timeoutMs) {
        org.springframework.web.servlet.mvc.method.annotation.SseEmitter emitter =
                new org.springframework.web.servlet.mvc.method.annotation.SseEmitter(timeoutMs);
        request.setStream(true);

        AtomicBoolean finished = new AtomicBoolean(false);
        AtomicReference<Call> callRef = new AtomicReference<>();

        ScheduledFuture<?> heartbeat = heartbeatScheduler.scheduleAtFixedRate(() -> {
            if (finished.get()) return;
            try {
                emitter.send(org.springframework.web.servlet.mvc.method.annotation.SseEmitter.event().comment("ping"));
            } catch (Exception e) {
                finished.set(true);
            }
        }, SSE_HEARTBEAT_INTERVAL_SECONDS, SSE_HEARTBEAT_INTERVAL_SECONDS, TimeUnit.SECONDS);

        Runnable cleanup = () -> {
            if (finished.compareAndSet(false, true)) {
                heartbeat.cancel(false);
                Call call = callRef.get();
                if (call != null) call.cancel();
            }
        };
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(e -> cleanup.run());

        long startTime = System.currentTimeMillis();
        sseExecutor.submit(() -> {
            int promptTokens = 0;
            int completionTokens = 0;
            boolean success = false;
            try {
                Request req = new Request.Builder()
                        .url(provider.getBaseUrl().replaceAll("/+$", "") + "/chat/completions")
                        .addHeader("Authorization", "Bearer " + provider.getApiKey())
                        .addHeader("Content-Type", "application/json")
                        .addHeader("Accept", "text/event-stream")
                        .addHeader("X-AI-Gateway-Provider", provider.getName())
                        .addHeader("X-Trace-Id", TraceManagerPlaceholder.getTraceId())
                        .post(RequestBody.create(mapper.writeValueAsString(request), MediaType.parse("application/json")))
                        .build();

                Call call = httpClient.newCall(req);
                callRef.set(call);

                try (Response resp = call.execute()) {
                    if (!resp.isSuccessful()) {
                        String bodyStr = resp.body() != null ? resp.body().string() : "";
                        throw new ProviderHttpException(resp.code(),
                                bodyStr.substring(0, Math.min(bodyStr.length(), 300)));
                    }
                    if (resp.body() == null) {
                        throw new ProviderHttpException(502, "empty stream body");
                    }

                    BufferedSource source = resp.body().source();
                    String line;
                    while (!finished.get() && (line = source.readUtf8Line()) != null) {
                        if (!line.startsWith("data:")) continue;   // 跳过 event:/注释行/空行
                        String data = line.substring(5).trim();
                        if (data.isEmpty()) continue;
                        if ("[DONE]".equals(data)) break;

                        // 部分厂商会在最后一个 chunk 带 usage，能拿到就用于计量
                        try {
                            JsonNode chunk = mapper.readTree(data);
                            JsonNode usage = chunk.get("usage");
                            if (usage != null && !usage.isNull()) {
                                promptTokens = usage.path("prompt_tokens").asInt(promptTokens);
                                completionTokens = usage.path("completion_tokens").asInt(completionTokens);
                            }
                        } catch (Exception ignored) {
                            // 非 JSON 的 data 原样转发，不中断流
                        }
                        emitter.send(org.springframework.web.servlet.mvc.method.annotation.SseEmitter.event().data(data));
                    }
                    success = true;
                    emitter.complete();
                }
            } catch (Exception e) {
                log.error("[stream] provider={} error: {}", provider.getName(), e.getMessage());
                try {
                    emitter.send(org.springframework.web.servlet.mvc.method.annotation.SseEmitter.event()
                            .data(mapper.writeValueAsString(Map.of("error", String.valueOf(e.getMessage())))));
                } catch (Exception ignored) {}
                emitter.completeWithError(e);
            } finally {
                cleanup.run();
                long latency = System.currentTimeMillis() - startTime;
                metrics.recordCall(provider.getName(), request.getModel(), "/chat/completions",
                        latency, success, promptTokens + completionTokens);
                webhookManager.push(success ? "call.completed" : "call.failed", Map.of(
                        "provider", provider.getName(),
                        "model", request.getModel(),
                        "latencyMs", latency,
                        "tokens", promptTokens + completionTokens,
                        "traceId", TraceManagerPlaceholder.getTraceId()));
            }
        });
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
