package com.example.aigateway.controller;

import com.example.aigateway.service.provider.EmbeddingProvider;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * Embedding 端点 - /v1/embeddings（OpenAI 兼容）
 *
 * 面试话术:
 * "除了 Chat，还支持 Embedding 端点，对齐 OpenAI 协议。
 *  内部调上游 Provider 的 Embedding API，返回向量数组。
 *  支持单条文本和批量向量化，方便做 RAG。"
 */
@Slf4j
@RestController
@RequestMapping("/v1")
public class EmbeddingController {

    private final EmbeddingProvider embeddingProvider;
    private final ObjectMapper mapper;

    public EmbeddingController(EmbeddingProvider embeddingProvider) {
        this.embeddingProvider = embeddingProvider;
        this.mapper = new ObjectMapper();
    }

    @PostMapping(value = "/embeddings",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> embeddings(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody JsonNode request) {

        String apiKey = extractApiKey(authHeader);
        String model = request.path("model").asText();
        JsonNode inputNode = request.path("input");

        if (model.isEmpty()) {
            return ResponseEntity.badRequest()
                    .body("{\"error\": \"model is required\"}");
        }

        // input 可以是 String 或 Array
        List<String> inputs;
        if (inputNode.isTextual()) {
            inputs = List.of(inputNode.asText());
        } else if (inputNode.isArray()) {
            inputs = new java.util.ArrayList<>();
            for (JsonNode n : inputNode) {
                inputs.add(n.asText());
            }
        } else {
            return ResponseEntity.badRequest()
                    .body("{\"error\": \"input must be string or array\"}");
        }

        long start = System.currentTimeMillis();
        try {
            List<double[]> embeddings = embeddingProvider.embed(model, inputs, apiKey);

            // 构造 OpenAI 风格响应
            var dataArray = mapper.createArrayNode();
            for (int i = 0; i < embeddings.size(); i++) {
                var obj = mapper.createObjectNode();
                obj.put("object", "embedding");
                obj.put("index", i);
                var vecNode = mapper.createArrayNode();
                for (double v : embeddings.get(i)) {
                    vecNode.add(v);
                }
                obj.set("embedding", vecNode);
                dataArray.add(obj);
            }

            var resp = mapper.createObjectNode();
            resp.put("object", "list");
            resp.put("model", model);
            resp.set("data", dataArray);

            log.info("[embeddings] model={} count={} cost={}ms", model, embeddings.size(),
                    System.currentTimeMillis() - start);
            return ResponseEntity.ok(resp.toString());
        } catch (Exception e) {
            log.error("[embeddings] error: {}", e.getMessage(), e);
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                    .body("{\"error\": \"" + e.getMessage() + "\"}");
        }
    }

    private String extractApiKey(String authHeader) {
        if (authHeader != null && authHeader.startsWith("Bearer ")) {
            return authHeader.substring(7);
        }
        return "anonymous";
    }
}
