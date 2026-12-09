package com.example.aigateway.service.provider;

import com.example.aigateway.config.ProviderProperties;
import com.example.aigateway.dto.ChatRequest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import okhttp3.*;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.concurrent.TimeUnit;

/**
 * Provider 适配器 - 统一不同模型厂商的协议
 *
 * 面试话术:
 * "这个类是 Strategy 模式——每个厂商一个 Adapter，统一实现 chat() 和 stream() 两个入口。
 * 好处是加新模型时不用改路由/限流/计费逻辑，只写一个新的 Provider 类就行。
 * OkHttp 是 Blocking 客户端，好处是 SSE 流式转发时能一行一行读上游 chunk。"
 */
@Slf4j
@Component
public class OpenAiCompatProvider {

    private final OkHttpClient httpClient;
    private final ObjectMapper mapper;

    public OpenAiCompatProvider() {
        this.httpClient = new OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(120, TimeUnit.SECONDS)   // 流式需要长连接
                .writeTimeout(30, TimeUnit.SECONDS)
                .build();
        this.mapper = new ObjectMapper();
    }

    /** 同步调用，返回完整 JSON */
    public JsonNode chat(ProviderProperties.Provider provider, ChatRequest request) throws Exception {
        String url = provider.getBaseUrl() + "/v1/chat/completions";
        String body = mapper.writeValueAsString(request);

        Request req = new Request.Builder()
                .url(url)
                .addHeader("Authorization", "Bearer " + provider.getApiKey())
                .addHeader("Content-Type", "application/json")
                .post(RequestBody.create(body, MediaType.parse("application/json")))
                .build();

        log.debug("[chat] provider={} model={} url={}", provider.getName(), request.getModel(), url);

        try (Response resp = httpClient.newCall(req).execute()) {
            if (!resp.isSuccessful()) {
                String err = resp.body() != null ? resp.body().string() : "empty body";
                log.error("[chat] provider={} status={} err={}", provider.getName(), resp.code(), err);
                throw new RuntimeException("Provider error: " + resp.code() + " " + err);
            }
            return mapper.readTree(resp.body().string());
        }
    }

    /** SSE 流式转发 - 把上游 stream 原样转发给客户端 */
    public SseEmitter stream(ProviderProperties.Provider provider,
                             ChatRequest request,
                             long timeoutMs) throws Exception {
        // 标记为流式
        request.setStream(true);

        String url = provider.getBaseUrl() + "/v1/chat/completions";
        String body = mapper.writeValueAsString(request);

        Request req = new Request.Builder()
                .url(url)
                .addHeader("Authorization", "Bearer " + provider.getApiKey())
                .addHeader("Content-Type", "application/json")
                .addHeader("Accept", "text/event-stream")
                .post(RequestBody.create(body, MediaType.parse("application/json")))
                .build();

        SseEmitter emitter = new SseEmitter(timeoutMs);

        // 异步转发
        httpClient.newCall(req).enqueue(new Callback() {
            @Override
            public void onFailure(Call call, java.io.IOException e) {
                log.error("[stream] provider={} upstream failure: {}", provider.getName(), e.getMessage());
                emitter.completeWithError(e);
            }

            @Override
            public void onResponse(Call call, Response response) throws java.io.IOException {
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(response.body().byteStream()))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        // OpenAI SSE 格式: data: {...}  或  data: [DONE]
                        if (line.startsWith("data:")) {
                            String data = line.substring(5).trim();
                            if ("[DONE]".equals(data)) {
                                emitter.send(SseEmitter.event().data("[DONE]"));
                                break;
                            }
                            emitter.send(SseEmitter.event().data(data));
                        }
                    }
                    emitter.complete();
                    log.info("[stream] provider={} done", provider.getName());
                } catch (Exception e) {
                    log.error("[stream] provider={} error: {}", provider.getName(), e.getMessage());
                    emitter.completeWithError(e);
                }
            }
        });

        return emitter;
    }
}
