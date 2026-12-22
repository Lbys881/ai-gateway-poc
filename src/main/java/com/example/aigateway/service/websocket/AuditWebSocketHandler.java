package com.example.aigateway.service.websocket;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * WebSocket 实时推送 - 审计事件/熔断状态变化
 *
 * 面试话术:
 * "WebSocket 用于看板实时刷新——审计新日志、熔断状态变化、限流命中都会推给前端。
 *  单机用 ConcurrentHashMap 存所有 Session，广播消息一行搞定。
 *  多实例部署用 Redis Pub/Sub 跨节点广播（Phase 2 加）。
 *  前端 admin.html 自动连 ws://host/ws/audit，收到消息就更新 DOM。"
 */
@Slf4j
@Component
public class AuditWebSocketHandler extends TextWebSocketHandler {

    private final ObjectMapper mapper = new ObjectMapper();
    private final Map<String, WebSocketSession> sessions = new ConcurrentHashMap<>();

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        sessions.put(session.getId(), session);
        log.info("[ws] session connected: {}, total: {}", session.getId(), sessions.size());
        send(session, Map.of("type", "connected", "total", sessions.size()));
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        sessions.remove(session.getId());
        log.info("[ws] session closed: {}, reason: {}, total: {}",
                session.getId(), status, sessions.size());
    }

    /** 广播一条消息给所有在线 Session */
    public void broadcast(Object payload) {
        Map<String, Object> wrapper = Map.of(
                "type", "event",
                "timestamp", System.currentTimeMillis(),
                "data", payload
        );
        String json;
        try {
            json = mapper.writeValueAsString(wrapper);
        } catch (Exception e) {
            log.warn("[ws] broadcast serialize failed: {}", e.getMessage());
            return;
        }

        for (WebSocketSession s : sessions.values()) {
            send(s, json);
        }
    }

    /** 推审计事件 */
    public void sendAuditEvent(String apiKey, String model, String provider,
                               String endpoint, long costMs, boolean success) {
        broadcast(Map.of(
                "event", "audit",
                "apiKey", apiKey,
                "model", model,
                "provider", provider,
                "endpoint", endpoint,
                "costMs", costMs,
                "success", success
        ));
    }

    /** 推熔断状态变化 */
    public void sendCircuitBreakerChange(String provider, String oldState, String newState) {
        broadcast(Map.of(
                "event", "circuit_breaker_change",
                "provider", provider,
                "oldState", oldState,
                "newState", newState
        ));
    }

    /** 推限流命中 */
    public void sendRateLimitHit(String apiKey) {
        broadcast(Map.of(
                "event", "rate_limit_hit",
                "apiKey", apiKey
        ));
    }

    private void send(WebSocketSession session, Object payload) {
        try {
            if (session.isOpen()) {
                String json = (payload instanceof String s) ? s : mapper.writeValueAsString(payload);
                session.sendMessage(new TextMessage(json));
            }
        } catch (Exception e) {
            log.warn("[ws] send failed session={}: {}", session.getId(), e.getMessage());
        }
    }

    public int getSessionCount() {
        return sessions.size();
    }
}
