package com.example.aigateway.service.provider;

import com.example.aigateway.config.ProviderProperties;
import com.example.aigateway.service.ratelimit.RateLimiter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import okhttp3.*;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Embedding Provider - 调上游 Embedding API
 *
 * 与 Chat Provider 解耦，独立管理 Embedding 模型的路由与调用。
 * 复用同一个 OkHttpClient 实例。
 */
@Slf4j
@Component
public class EmbeddingProvider {

    private final OkHttpClient httpClient;
    private final ObjectMapper mapper;
    private final ProviderProperties properties;
    private final RateLimiter rateLimiter;

    public EmbeddingProvider(ProviderProperties properties, RateLimiter rateLimiter) {
        this.properties = properties;
        this.rateLimiter = rateLimiter;
        this.httpClient = new OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .build();
        this.mapper = new ObjectMapper();
    }

    /**
     * 调用 Embedding API
     * @param model 模型名，如 text-embedding-v2
     * @param input 要向量化的文本（单条或列表）
     * @param apiKey 调用方 API Key（限流用）
     * @return embedding 向量数组
     */
    public List<double[]> embed(String model, List<String> input, String apiKey) throws Exception {
        // 限流
        if (!rateLimiter.tryAcquire(apiKey + ":embed")) {
            throw new RuntimeException("rate limit exceeded for embeddings");
        }

        // 找第一个支持该 embedding 模型的 provider
        ProviderProperties.Provider provider = findEmbeddingProvider(model);
        if (provider == null) {
            throw new IllegalArgumentException("No provider supports embedding model: " + model);
        }

        String url = provider.getBaseUrl() + "/v1/embeddings";

        // 构造请求体
        var bodyNode = mapper.createObjectNode();
        bodyNode.put("model", model);
        bodyNode.set("input", mapper.valueToTree(input));
        String body = mapper.writeValueAsString(bodyNode);

        Request req = new Request.Builder()
                .url(url)
                .addHeader("Authorization", "Bearer " + provider.getApiKey())
                .addHeader("Content-Type", "application/json")
                .post(RequestBody.create(body, MediaType.parse("application/json")))
                .build();

        long start = System.currentTimeMillis();
        try (Response resp = httpClient.newCall(req).execute()) {
            if (!resp.isSuccessful()) {
                String err = resp.body() != null ? resp.body().string() : "empty body";
                log.error("[embed] provider={} status={} err={}", provider.getName(), resp.code(), err);
                throw new RuntimeException("Embedding provider error: " + resp.code());
            }

            JsonNode root = mapper.readTree(resp.body().string());
            long cost = System.currentTimeMillis() - start;
            log.info("[embed] model={} provider={} cost={}ms", model, provider.getName(), cost);

            // 解析 data[].embedding
            List<double[]> embeddings = new java.util.ArrayList<>();
            JsonNode dataNode = root.get("data");
            if (dataNode != null && dataNode.isArray()) {
                for (JsonNode item : dataNode) {
                    JsonNode embNode = item.get("embedding");
                    if (embNode != null && embNode.isArray()) {
                        double[] vec = new double[embNode.size()];
                        for (int i = 0; i < embNode.size(); i++) {
                            vec[i] = embNode.get(i).asDouble();
                        }
                        embeddings.add(vec);
                    }
                }
            }
            return embeddings;
        }
    }

    private ProviderProperties.Provider findEmbeddingProvider(String model) {
        return properties.getProviders().stream()
                .filter(p -> p.isEnabled())
                .filter(p -> p.getModels().contains(model))
                .findFirst()
                .orElse(null);
    }
}
