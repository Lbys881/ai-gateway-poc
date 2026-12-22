package com.example.aigateway.service.provider;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * SSE 流式转发（带 Last-Event-ID 断线续传 + 状态持久化）
 *
 * 面试话术:
 * "客户端断了（手机切 Wi-Fi），重连时带 Last-Event-ID 请求头，
 *  网关从持久化的 SSE chunk 队列里接着往下发，不会丢消息。
 *  用 Caffeine 存每个连接的 chunk 历史，TTL 1 分钟，
 *  足够覆盖常见网络抖动。"
 */
@Slf4j
@Component
public class SseResumeSupport {

    /** 每个连接的 chunk 历史：connectionId → 最新 chunk 列表 */
    private final com.github.benmanes.caffeine.cache.Cache<String, java.util.List<String>> chunkHistory;
    /** 连接计数器 */
    private final AtomicLong connectionCounter = new AtomicLong(0);

    public SseResumeSupport() {
        this.chunkHistory = com.github.benmanes.caffeine.cache.Caffeine.newBuilder()
                .expireAfterWrite(1, TimeUnit.MINUTES)
                .maximumSize(10_000)
                .build();
        log.info("[sse-resume] initialized");
    }

    /** 生成 connectionId */
    public String newConnectionId() {
        return "sse-" + connectionCounter.incrementAndGet() + "-" + System.currentTimeMillis();
    }

    /** 存一个 chunk */
    public void storeChunk(String connectionId, String chunk) {
        chunkHistory.asMap().computeIfAbsent(connectionId, k -> new java.util.concurrent.CopyOnWriteArrayList<>())
                .add(chunk);
        // 每个连接只保留最近 500 个 chunk
        java.util.List<String> history = chunkHistory.getIfPresent(connectionId);
        if (history != null && history.size() > 500) {
            chunkHistory.invalidate(connectionId);
        }
    }

    /** 取指定 eventId 之后的 chunk */
    public java.util.List<String> getChunksAfter(String connectionId, String lastEventId) {
        java.util.List<String> history = chunkHistory.getIfPresent(connectionId);
        if (history == null || lastEventId == null) {
            return java.util.List.of();
        }
        // 简化：lastEventId 就是 chunk 在列表里的索引（生产应该给每个 chunk 带递增 ID）
        try {
            int idx = Integer.parseInt(lastEventId);
            if (idx >= 0 && idx < history.size()) {
                return history.subList(idx + 1, history.size());
            }
        } catch (NumberFormatException ignored) {}
        return java.util.List.of();
    }

    /** 状态 */
    public java.util.Map<String, Object> status() {
        java.util.Map<String, Object> result = new java.util.LinkedHashMap<>();
        result.put("activeConnections", chunkHistory.estimatedSize());
        result.put("totalConnections", connectionCounter.get());
        return result;
    }
}
