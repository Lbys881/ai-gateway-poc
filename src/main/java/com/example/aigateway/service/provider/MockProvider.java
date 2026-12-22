package com.example.aigateway.service.provider;

import com.example.aigateway.config.ProviderProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Mock Provider - 完全离线可跑的模拟实现
 *
 * 面试话术:
 * "离线 Demo 专用——面试官让现场演示，没 API Key 也能跑完整链路。
 *  返回结构严格对齐 OpenAI 协议，包含 usage / choices / finish_reason。
 *  内置三个模拟模型：
 *  - mock-chat: 反射用户输入（echo 模式）
 *  - mock-slow: 故意延迟 2-3s（模拟上游推理）
 *  - mock-error: 随机抛错（演示熔断触发）
 *  对面试来说这个超重要——现场不让你联网也能演示功能。"
 */
@Slf4j
@Component
public class MockProvider {

    private final ObjectMapper mapper = new ObjectMapper();
    private final Map<String, MockConfig> mocks = new ConcurrentHashMap<>();
    private final AtomicInteger counter = new AtomicInteger(0);

    public MockProvider() {
        mocks.put("mock-chat", new MockConfig(200, 0, 0, false));
        mocks.put("mock-slow", new MockConfig(200, 2500, 0, false));
        mocks.put("mock-error", new MockConfig(500, 0, 0.3, true)); // 30% 概率 500
        mocks.put("mock-embedding", new MockConfig(200, 0, 0, false));
    }

    /** 判断是不是 mock 模型 */
    public boolean isMockModel(String model) {
        return mocks.containsKey(model);
    }

    /** Chat 调用 */
    public JsonNode chat(String model, List<Map<String, Object>> messages) throws Exception {
        MockConfig cfg = mocks.getOrDefault(model, mocks.get("mock-chat"));

        // 模拟错误
        if (cfg.randomError && Math.random() < cfg.errorRate) {
            Thread.sleep(100);
            throw new OpenAiCompatProvider.ProviderHttpException(500, "mock 500 error for demo");
        }

        // 模拟延迟
        Thread.sleep(cfg.delayMs);

        // 反射用户最后一条消息
        String lastContent = "Hello from Mock Provider! 你说的是：";
        for (int i = messages.size() - 1; i >= 0; i--) {
            Object c = messages.get(i).get("content");
            if (c != null && !"assistant".equals(messages.get(i).get("role"))) {
                lastContent += c.toString();
                break;
            }
        }

        int promptTokens = 50;
        int completionTokens = 20;
        int totalTokens = promptTokens + completionTokens;

        counter.incrementAndGet();

        Map<String, Object> resp = new HashMap<>();
        resp.put("id", "mock-resp-" + System.currentTimeMillis());
        resp.put("object", "chat.completion");
        resp.put("created", System.currentTimeMillis() / 1000);
        resp.put("model", model);
        resp.put("choices", List.of(Map.of(
                "index", 0,
                "message", Map.of("role", "assistant", "content", lastContent),
                "finish_reason", "stop"
        )));
        resp.put("usage", Map.of(
                "prompt_tokens", promptTokens,
                "completion_tokens", completionTokens,
                "total_tokens", totalTokens
        ));

        return mapper.valueToTree(resp);
    }

    /** Embedding 调用 - 返回固定维度向量 */
    public JsonNode embed(String model, List<String> inputs) throws Exception {
        MockConfig cfg = mocks.getOrDefault(model, mocks.get("mock-embedding"));
        Thread.sleep(cfg.delayMs);

        int dim = 128;  // 固定 128 维
        int promptTokens = 10;
        int totalTokens = promptTokens;

        List<double[]> embeddings = new java.util.ArrayList<>();
        Random r = new Random(42);  // 固定 seed，确保相同输入相同输出
        for (String input : inputs) {
            r.setSeed(input.hashCode());
            double[] vec = new double[dim];
            double norm = 0;
            for (int i = 0; i < dim; i++) {
                vec[i] = r.nextGaussian();
                norm += vec[i] * vec[i];
            }
            // L2 归一化
            norm = Math.sqrt(norm);
            for (int i = 0; i < dim; i++) vec[i] /= norm;
            embeddings.add(vec);
        }

        List<Map<String, Object>> data = new java.util.ArrayList<>();
        for (int i = 0; i < embeddings.size(); i++) {
            Map<String, Object> one = new HashMap<>();
            one.put("object", "embedding");
            one.put("index", i);
            one.put("embedding", embeddings.get(i));
            data.add(one);
        }

        Map<String, Object> resp = new HashMap<>();
        resp.put("object", "list");
        resp.put("model", model);
        resp.put("data", data);
        resp.put("usage", Map.of(
                "prompt_tokens", promptTokens,
                "total_tokens", totalTokens
        ));

        return mapper.valueToTree(resp);
    }

    /** SSE 流式（mock 版） */
    public java.util.List<String> streamChunks(String model, List<Map<String, Object>> messages) throws Exception {
        JsonNode full = chat(model, messages);
        String content = full.path("choices").path(0).path("message").path("content").asText("");

        java.util.List<String> chunks = new java.util.ArrayList<>();
        // 按字切分模拟 SSE chunk
        for (char c : content.toCharArray()) {
            Map<String, Object> delta = Map.of("delta", Map.of("content", String.valueOf(c)));
            chunks.add(mapper.writeValueAsString(Map.of(
                    "choices", List.of(Map.of("delta", delta, "finish_reason", (Object) null))
            )));
        }
        chunks.add(mapper.writeValueAsString(Map.of(
                "choices", List.of(Map.of("delta", Map.of(), "finish_reason", "stop")),
                "usage", full.path("usage")
        )));
        return chunks;
    }

    /** 状态 */
    public Map<String, Object> status() {
        Map<String, Object> result = new java.util.LinkedHashMap<>();
        result.put("type", "mock");
        result.put("callCount", counter.get());
        result.put("mockModels", mocks.keySet());
        return result;
    }

    public record MockConfig(int statusCode, int delayMs, double errorRate, boolean randomError) {}
}
