package com.example.aigateway.controller;

import com.example.aigateway.common.ApiResponse;
import com.example.aigateway.common.ErrorCode;
import com.example.aigateway.service.provider.MockProvider;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.Map;

/**
 * Mock 模式端点 - 离线演示专用
 *
 * 面试话术:
 * "现场 Demo 不让联网？切 mock 模式照样演示完整链路：
 *  mock-chat 反射用户输入、mock-slow 模拟上游延迟、mock-error 触发熔断。
 *  curl 打 mock-error 连续调 10 次 → 看 /v1/admin/circuit-breakers 里 Provider 直接变 OPEN。
 *  这个能证明你真懂熔断——不是背概念，是能触发、能观察、能解释。"
 */
@Slf4j
@RestController
@RequestMapping("/v1/mock")
public class MockController {

    private final MockProvider mockProvider;

    public MockController(MockProvider mockProvider) {
        this.mockProvider = mockProvider;
    }

    /** Chat（mock 版） */
    @PostMapping(value = "/chat", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<Object>> mockChat(@RequestBody Map<String, Object> body) {
        String model = (String) body.getOrDefault("model", "mock-chat");
        @SuppressWarnings("unchecked")
        java.util.List<Map<String, Object>> messages = (java.util.List) body.getOrDefault("messages", java.util.List.of());

        try {
            JsonNode resp = mockProvider.chat(model, messages);
            return ResponseEntity.ok(ApiResponse.ok(resp));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                    .body(ApiResponse.error(ErrorCode.PROVIDER_HTTP_ERROR, e.getMessage()));
        }
    }

    /** SSE 流式（mock 版） */
    @GetMapping(value = "/chat/stream/{model}", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter mockStream(@PathVariable String model,
                                  @RequestParam(defaultValue = "hi") String content) {
        SseEmitter emitter = new SseEmitter(30_000L);
        new Thread(() -> {
            try {
                JsonNode resp = mockProvider.chat(model, java.util.List.of(Map.of("role", "user", "content", content)));
                String fullContent = resp.path("choices").path(0).path("message").path("content").asText();

                for (char c : fullContent.toCharArray()) {
                    emitter.send(SseEmitter.event().data(String.valueOf(c)));
                    Thread.sleep(30);
                }
                emitter.send(SseEmitter.event().data("[DONE]"));
                emitter.complete();
            } catch (Exception e) {
                emitter.completeWithError(e);
            }
        }, "mock-stream").start();
        return emitter;
    }

    /** Embedding（mock 版） */
    @PostMapping(value = "/embeddings", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<Object>> mockEmbeddings(@RequestBody Map<String, Object> body) {
        String model = (String) body.getOrDefault("model", "mock-embedding");
        @SuppressWarnings("unchecked")
        java.util.List<String> inputs = (java.util.List) body.getOrDefault("input", java.util.List.of("hello"));

        try {
            JsonNode resp = mockProvider.embed(model, inputs);
            return ResponseEntity.ok(ApiResponse.ok(resp));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error(ErrorCode.RAG_EMBEDDING_FAILED, e.getMessage()));
        }
    }

    /** 状态 */
    @GetMapping("/status")
    public ResponseEntity<ApiResponse<Object>> status() {
        return ResponseEntity.ok(ApiResponse.ok(mockProvider.status()));
    }
}
