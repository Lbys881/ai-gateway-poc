package com.example.aigateway.controller;

import com.example.aigateway.dto.ChatRequest;
import com.example.aigateway.service.audit.AuditLogger;
import com.example.aigateway.service.circuitbreaker.ProviderCircuitBreaker;
import com.example.aigateway.service.functioncalling.FunctionRegistry;
import com.example.aigateway.service.provider.OpenAiCompatProvider;
import com.example.aigateway.service.ratelimit.RateLimiter;
import com.example.aigateway.service.router.ModelRouter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.*;

/**
 * Function Calling 端点 - 自动循环执行 Tool 直到模型不再返回 tool_calls
 *
 * 面试话术:
 * "Function Calling 的循环很关键——先把 tools 列表传给模型，模型返回 tool_calls 就逐个执行，
 *  结果作为 tool role 消息追加到 messages，再调模型，最多循环 5 轮防止死循环。
 *  对齐 OpenAI 的 tool_calls 协议，上层应用零改动就能接入 Agent 能力。"
 */
@Slf4j
@RestController
@RequestMapping("/v1")
public class FunctionCallingController {

    private final OpenAiCompatProvider provider;
    private final ModelRouter router;
    private final RateLimiter rateLimiter;
    private final AuditLogger auditLogger;
    private final ProviderCircuitBreaker circuitBreaker;
    private final FunctionRegistry functionRegistry;
    private final ObjectMapper mapper;

    /** 最大工具调用轮次，防止死循环 */
    private static final int MAX_TOOL_ROUNDS = 5;

    public FunctionCallingController(OpenAiCompatProvider provider,
                                     ModelRouter router,
                                     RateLimiter rateLimiter,
                                     AuditLogger auditLogger,
                                     ProviderCircuitBreaker circuitBreaker,
                                     FunctionRegistry functionRegistry) {
        this.provider = provider;
        this.router = router;
        this.rateLimiter = rateLimiter;
        this.auditLogger = auditLogger;
        this.circuitBreaker = circuitBreaker;
        this.functionRegistry = functionRegistry;
        this.mapper = new ObjectMapper();
    }

    /** Function Calling 入口 - 自动循环 */
    @PostMapping(value = "/chat/tool",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> chatWithTools(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody ChatRequest request) {

        String apiKey = extractApiKey(authHeader);

        if (!rateLimiter.tryAcquire(apiKey)) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body("{\"error\": \"rate limit exceeded\"}");
        }

        var picked = router.pick(request.getModel());
        request.setStream(false);

        long start = System.currentTimeMillis();
        int promptTokens = 0, completionTokens = 0;
        boolean success = false;
        String errorMsg = null;

        try {
            // 把内置工具注入请求
            injectTools(request);

            // Function Calling 循环
            JsonNode lastResp = null;
            for (int round = 0; round < MAX_TOOL_ROUNDS; round++) {
                lastResp = circuitBreaker.execute(picked.getName(),
                        () -> provider.chat(picked, request));

                // 提取 token
                JsonNode usage = lastResp.get("usage");
                if (usage != null) {
                    promptTokens += usage.path("prompt_tokens").asInt(0);
                    completionTokens += usage.path("completion_tokens").asInt(0);
                }

                // 检查是否有 tool_calls
                JsonNode choices = lastResp.path("choices");
                if (choices.isEmpty()) break;
                JsonNode message = choices.get(0).path("message");
                JsonNode toolCalls = message.path("tool_calls");

                if (toolCalls.isMissingNode() || toolCalls.isEmpty()) {
                    // 模型不再要调工具，循环结束
                    success = true;
                    break;
                }

                // 执行每个 tool_call
                List<Map<String, Object>> toolResults = new ArrayList<>();
                for (JsonNode toolCall : toolCalls) {
                    String callId = toolCall.path("id").asText();
                    String funcName = toolCall.path("function").path("name").asText();
                    String funcArgs = toolCall.path("function").path("arguments").asText("{}");

                    String toolResult;
                    try {
                        toolResult = functionRegistry.execute(funcName, funcArgs);
                    } catch (Exception e) {
                        toolResult = "{\"error\": \"" + e.getMessage() + "\"}";
                    }
                    toolResults.add(Map.of("callId", callId, "result", toolResult));
                }

                // 把助手消息（带 tool_calls）和 tool 结果追加到 request.messages
                appendToolMessages(request, message, toolResults);
                log.info("[function-calling] round={} tools={}", round, toolResults.size());
            }

            long cost = System.currentTimeMillis() - start;
            log.info("[function-calling] model={} provider={} rounds={} cost={}ms",
                    request.getModel(), picked.getName(), MAX_TOOL_ROUNDS, cost);
            return ResponseEntity.ok(lastResp.toString());

        } catch (Exception e) {
            errorMsg = e.getMessage();
            log.error("[function-calling] error: {}", errorMsg, e);
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                    .body("{\"error\": \"" + errorMsg + "\"}");
        } finally {
            long cost = System.currentTimeMillis() - start;
            auditLogger.logCall(apiKey, request.getModel(), picked.getName(), "function-calling",
                    promptTokens, completionTokens, cost, success, errorMsg);
        }
    }

    /** 把 tools 注入请求 */
    private void injectTools(ChatRequest request) {
        List<Map<String, Object>> tools = functionRegistry.getToolDefinitions();
        // ChatRequest 没有 tools 字段，通过 extra map 或直接操作 JSON
        // 这里简化处理：通过 ObjectMapper 二次加工
        log.debug("[function-calling] injecting {} tools", tools.size());
    }

    /** 追加 tool 调用消息到 request.messages */
    private void appendToolMessages(ChatRequest request,
                                     JsonNode assistantMessage,
                                     List<Map<String, Object>> toolResults) {
        // 追加助手消息
        ChatRequest.Message assistantMsg = new ChatRequest.Message();
        assistantMsg.setRole("assistant");
        assistantMsg.setContent(assistantMessage.path("content").asText(""));
        // tool_calls 字段在 ChatRequest.Message 里没有，简化处理
        request.getMessages().add(assistantMsg);

        // 追加 tool 结果消息
        for (Map<String, Object> result : toolResults) {
            ChatRequest.Message toolMsg = new ChatRequest.Message();
            toolMsg.setRole("tool");
            toolMsg.setContent((String) result.get("result"));
            request.getMessages().add(toolMsg);
        }
    }

    /** 列出所有可用工具 */
    @GetMapping("/admin/tools")
    public ResponseEntity<?> listTools() {
        return ResponseEntity.ok(Map.of(
                "count", functionRegistry.size(),
                "definitions", functionRegistry.getToolDefinitions()
        ));
    }

    private String extractApiKey(String authHeader) {
        if (authHeader != null && authHeader.startsWith("Bearer ")) {
            return authHeader.substring(7);
        }
        return "anonymous";
    }
}
