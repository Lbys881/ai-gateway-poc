package com.example.aigateway.controller;

import com.example.aigateway.dto.ChatRequest;
import com.example.aigateway.service.audit.AuditLogger;
import com.example.aigateway.service.circuitbreaker.ProviderCircuitBreaker;
import com.example.aigateway.service.conversation.ConversationStore;
import com.example.aigateway.service.provider.OpenAiCompatProvider;
import com.example.aigateway.service.ratelimit.RateLimiter;
import com.example.aigateway.service.router.ModelRouter;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.*;

/**
 * 带会话记忆的 Chat 端点 - 自动加载历史 + 追加本轮消息
 *
 * 面试话术:
 * "ConversationChatController 是在 ChatController 之上加了会话层——
 *  请求带 conversationId 就自动从 SQLite 加载历史拼到 messages 里，
 *  调用完后把本轮的 user + assistant 消息存回去。
 *  上层应用不用自己维护多轮上下文，直接 conversationId 复用就行。"
 */
@Slf4j
@RestController
@RequestMapping("/v1")
public class ConversationChatController {

    private final ModelRouter router;
    private final OpenAiCompatProvider provider;
    private final RateLimiter rateLimiter;
    private final AuditLogger auditLogger;
    private final ProviderCircuitBreaker circuitBreaker;
    private final ConversationStore conversationStore;

    /** 加载最近多少条历史喂给模型 */
    private static final int MAX_HISTORY = 20;

    public ConversationChatController(ModelRouter router,
                                       OpenAiCompatProvider provider,
                                       RateLimiter rateLimiter,
                                       AuditLogger auditLogger,
                                       ProviderCircuitBreaker circuitBreaker,
                                       ConversationStore conversationStore) {
        this.router = router;
        this.provider = provider;
        this.rateLimiter = rateLimiter;
        this.auditLogger = auditLogger;
        this.circuitBreaker = circuitBreaker;
        this.conversationStore = conversationStore;
    }

    /** 带记忆的 Chat，请求体里带 conversationId 字段 */
    @PostMapping(value = "/conversation/chat",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> conversationChat(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody Map<String, Object> body) {

        String apiKey = extractApiKey(authHeader);
        String model = (String) body.get("model");
        String conversationId = (String) body.get("conversationId");

        // 解析 messages
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> messagesInput = (List<Map<String, Object>>) body.get("messages");
        if (messagesInput == null || messagesInput.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "messages is required"));
        }
        String userMessage = (String) messagesInput.get(messagesInput.size() - 1).get("content");

        // 创建或获取会话
        boolean isNew = (conversationId == null || conversationId.isBlank());
        if (isNew) {
            conversationId = conversationStore.createConversation(apiKey, model, "New");
        }

        // 加载历史
        List<Map<String, Object>> history = conversationStore.getMessages(conversationId, MAX_HISTORY);

        // 组装完整 messages = 历史 + 本轮 user message
        List<Map<String, Object>> fullMessages = new ArrayList<>();
        for (Map<String, Object> h : history) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("role", h.get("role"));
            m.put("content", h.get("content"));
            fullMessages.add(m);
        }
        fullMessages.add(Map.of("role", "user", "content", userMessage));

        ChatRequest request = new ChatRequest();
        request.setModel(model);
        request.setStream(false);
        request.setMessages(fromMapList(fullMessages));

        // 限流 + 鉴权
        if (!rateLimiter.tryAcquire(apiKey)) {
            conversationStore.addMessage(conversationId, "user", userMessage);
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(Map.of("error", "rate limit exceeded", "conversationId", conversationId));
        }

        var picked = router.pick(model);
        long start = System.currentTimeMillis();
        int promptTokens = 0, completionTokens = 0;
        boolean success = false;
        String errorMsg = null;

        try {
            JsonNode resp = circuitBreaker.execute(picked.getName(),
                    () -> provider.chat(picked, request));
            success = true;

            JsonNode usage = resp.get("usage");
            if (usage != null) {
                promptTokens = usage.path("prompt_tokens").asInt(0);
                completionTokens = usage.path("completion_tokens").asInt(0);
            }

            // 提取 assistant 回复
            String assistantReply = resp.path("choices").path(0).path("message").path("content").asText("");

            // 存历史
            conversationStore.addMessage(conversationId, "user", userMessage);
            conversationStore.addMessage(conversationId, "assistant", assistantReply);

            long cost = System.currentTimeMillis() - start;
            log.info("[conv-chat] convId={} model={} cost={}ms history={}",
                    conversationId, model, cost, history.size());

            // 返回结果里带上 conversationId
            return ResponseEntity.ok(Map.of(
                    "conversationId", conversationId,
                    "isNew", isNew,
                    "response", resp.toString(),
                    "historyCount", history.size() + 2  // +2 本轮
            ));

        } catch (Exception e) {
            errorMsg = e.getMessage();
            conversationStore.addMessage(conversationId, "user", userMessage);
            log.error("[conv-chat] error: {}", errorMsg, e);
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                    .body(Map.of("error", errorMsg, "conversationId", conversationId));
        } finally {
            long cost = System.currentTimeMillis() - start;
            auditLogger.logCall(apiKey, model, picked.getName(), "conversation-chat",
                    promptTokens, completionTokens, cost, success, errorMsg);
        }
    }

    /** 列出会话 */
    @GetMapping("/conversation/list")
    public ResponseEntity<?> list(
            @RequestHeader(value = "Authorization", required = false) String authHeader) {
        String apiKey = extractApiKey(authHeader);
        return ResponseEntity.ok(Map.of("conversations", conversationStore.listConversations(apiKey)));
    }

    /** 查某个会话历史 */
    @GetMapping("/conversation/{id}/messages")
    public ResponseEntity<?> getMessages(@PathVariable String id,
                                         @RequestParam(defaultValue = "50") int limit) {
        return ResponseEntity.ok(Map.of("conversationId", id, "messages", conversationStore.getMessages(id, limit)));
    }

    /** 删除会话 */
    @DeleteMapping("/conversation/{id}")
    public ResponseEntity<?> delete(@PathVariable String id) {
        conversationStore.deleteConversation(id);
        return ResponseEntity.ok(Map.of("message", "deleted", "id", id));
    }

    private List<ChatRequest.Message> fromMapList(List<Map<String, Object>> maps) {
        List<ChatRequest.Message> list = new ArrayList<>();
        for (Map<String, Object> m : maps) {
            ChatRequest.Message msg = new ChatRequest.Message();
            msg.setRole((String) m.get("role"));
            msg.setContent(m.get("content"));
            list.add(msg);
        }
        return list;
    }

    private String extractApiKey(String authHeader) {
        if (authHeader != null && authHeader.startsWith("Bearer ")) {
            return authHeader.substring(7);
        }
        return "anonymous";
    }
}
