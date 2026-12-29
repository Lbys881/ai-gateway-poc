package com.example.aigateway.service.idempotency;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * 幂等性请求去重 - 防止客户端重试造成重复扣费/重复调用
 *
 * 面试话术:
 * "AI 网关要 Token 计费，客户端网络抖动重试一次 = 双倍扣费。
 *  标准解法：客户端请求头带 Idempotency-Key（UUID），
 *  服务端存 24 小时，相同 key 重复请求直接返回第一次的响应。
 *  实现上用 Servlet Filter + ContentCachingResponseWrapper 缓存完整响应 body，
 *  重放时带上 X-Idempotent-Replay 头；流式（SSE）响应不缓冲、不缓存。
 *  用 Caffeine 存 key → responseBody 映射，TTL 24 小时。
 *  生产接 Redis 跨实例共享，扣费用数据库事务锁兜底。"
 */
@Slf4j
@Component
public class IdempotencyFilter extends OncePerRequestFilter {

    /** Idempotency-Key → 上次响应 */
    private final Cache<String, IdempotencyRecord> cache;

    public IdempotencyFilter() {
        this.cache = Caffeine.newBuilder()
                .expireAfterWrite(Duration.ofHours(24))  // 24 小时有效
                .maximumSize(1_000_000)
                .build();
        log.info("[idempotency] initialized, TTL=24h");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        // 只对 POST 检查
        if (!"POST".equalsIgnoreCase(request.getMethod())) {
            filterChain.doFilter(request, response);
            return;
        }

        String idempotencyKey = request.getHeader("Idempotency-Key");
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            filterChain.doFilter(request, response);
            return;
        }

        // SSE 流式响应不能整体缓冲（要边生成边下发），跳过幂等缓存
        String accept = request.getHeader("Accept");
        if (accept != null && accept.contains("text/event-stream")) {
            filterChain.doFilter(request, response);
            return;
        }

        String compositeKey = request.getRequestURI() + ":" + idempotencyKey;

        IdempotencyRecord existing = cache.getIfPresent(compositeKey);
        if (existing != null) {
            log.info("[idempotency] duplicate request, replaying cached response key={}", compositeKey);
            response.setStatus(existing.status());
            response.setContentType(existing.contentType());
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.setHeader("X-Idempotent-Replay", "true");
            response.setHeader("X-Original-Timestamp", String.valueOf(existing.timestamp()));
            response.getWriter().write(existing.responseBody());
            return;
        }

        // 首次请求：包装响应拿到完整 body，再写回真实响应
        ContentCachingResponseWrapper wrapper = new ContentCachingResponseWrapper(response);
        try {
            filterChain.doFilter(request, wrapper);
        } finally {
            int status = wrapper.getStatus();
            byte[] body = wrapper.getContentAsByteArray();
            String contentType = wrapper.getContentType() != null
                    ? wrapper.getContentType() : "application/json";
            wrapper.copyBodyToResponse();

            // 只缓存成功响应（2xx/3xx）
            if (status < 400) {
                cache.put(compositeKey, new IdempotencyRecord(status,
                        new String(body, StandardCharsets.UTF_8), contentType,
                        System.currentTimeMillis()));
            }
        }
    }

    /** 状态 */
    public java.util.Map<String, Object> status() {
        java.util.Map<String, Object> result = new java.util.LinkedHashMap<>();
        result.put("estimatedSize", cache.estimatedSize());
        result.put("ttlHours", 24);
        return result;
    }

    public record IdempotencyRecord(int status, String responseBody, String contentType, long timestamp) {}
}
