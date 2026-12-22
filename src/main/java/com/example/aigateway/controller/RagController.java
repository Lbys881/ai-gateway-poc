package com.example.aigateway.controller;

import com.example.aigateway.service.rag.RagService;
import com.example.aigateway.service.rag.VectorStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.*;

/**
 * RAG 端点 - /v1/rag/*
 *
 * 面试话术:
 * "独立的 RAG 端点，支持文档入库和语义检索。
 *  入库传 docId + content，内部调 Embedding Provider 向量化后存内存。
 *  检索传 query，返回 TopK 相似文档的原文和相似度分数。"
 */
@Slf4j
@RestController
@RequestMapping("/v1/rag")
public class RagController {

    private final RagService ragService;

    public RagController(RagService ragService) {
        this.ragService = ragService;
    }

    /** 入库 */
    @PostMapping("/ingest")
    public ResponseEntity<?> ingest(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody Map<String, Object> body) {

        String apiKey = extractApiKey(authHeader);

        @SuppressWarnings("unchecked")
        Map<String, String> documents = (Map<String, String>) body.get("documents");

        if (documents == null || documents.isEmpty()) {
            return ResponseEntity.badRequest()
                    .body(Map.of("error", "documents is required: {docId: content, ...}"));
        }

        String model = (String) body.get("model");
        try {
            int count = ragService.ingest(model, apiKey, documents);
            return ResponseEntity.ok(Map.of("ingested", count));
        } catch (Exception e) {
            log.error("[rag/ingest] error: {}", e.getMessage(), e);
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                    .body(Map.of("error", e.getMessage()));
        }
    }

    /** 检索 */
    @PostMapping("/retrieve")
    public ResponseEntity<?> retrieve(@RequestBody Map<String, Object> body) {
        String query = (String) body.get("query");
        Integer k = (Integer) body.getOrDefault("k", 5);
        Double threshold = (Double) body.getOrDefault("threshold", 0.5);

        if (query == null || query.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "query is required"));
        }

        try {
            List<VectorStore.ScoredEntry> results = ragService.retrieve(query, k, threshold);
            List<Map<String, Object>> out = new ArrayList<>();
            for (VectorStore.ScoredEntry r : results) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("docId", r.entry().docId());
                item.put("score", Math.round(r.score() * 10000) / 10000.0);
                item.put("content", r.entry().content());
                out.add(item);
            }
            return ResponseEntity.ok(Map.of("results", out, "count", out.size()));
        } catch (Exception e) {
            log.error("[rag/retrieve] error: {}", e.getMessage(), e);
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                    .body(Map.of("error", e.getMessage()));
        }
    }

    /** 查看当前存储数量 */
    @GetMapping("/count")
    public ResponseEntity<?> count() {
        return ResponseEntity.ok(Map.of("total", ragService.count()));
    }

    private String extractApiKey(String authHeader) {
        if (authHeader != null && authHeader.startsWith("Bearer ")) {
            return authHeader.substring(7);
        }
        return "anonymous";
    }
}
