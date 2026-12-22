package com.example.aigateway.config;

import com.example.aigateway.service.websocket.AuditWebSocketHandler;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/**
 * WebSocket 配置
 */
@Configuration
@EnableWebSocket
public class WebSocketConfig implements WebSocketConfigurer {

    private final AuditWebSocketHandler auditHandler;

    public WebSocketConfig(AuditWebSocketHandler auditHandler) {
        this.auditHandler = auditHandler;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(auditHandler, "/ws/audit")
                .setAllowedOriginPatterns("*")
                .withSockJS();
    }
}
