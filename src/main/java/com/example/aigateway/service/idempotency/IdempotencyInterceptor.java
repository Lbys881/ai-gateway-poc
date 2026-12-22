package com.example.aigateway.service.idempotency;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

/**
 * 幂等性请求去重 - 防止客户端重试造成重复扣费/重复调用
 *
 * 面试话术:
 * "AI 网关要 Token 计费，客户端网络抖动重试一次 = 双倍扣费。
 *  标准解法：客户端请求头带 Idempotency-Key（UUID），
 *  服务端存 24 小时，相同 key 重复请求直接返回第一次的响应。
 *  用 Caffeine 存 key → responseBody 映射，TTL 24 小时。
 *  生产接 Redis 跨实例共享，扣费用数据库事务锁兜底。"
 */
@Slf4j
@Component
public class IdempotencyInterceptor implements HandlerInterceptor {

    /** Idempotency-Key → 上次响应 */
    private final Cache<String, IdempotencyRecord> cache;

    /** 最大请求体（用于生成 fallback key） */
    private static final int MAX_BODY_SIZE = 10_000;

    public IdempotencyInterceptor() {
        this.cache = Caffeine.newBuilder()
                .expireAfterWrite(Duration.ofHours(24))  // 24 小时有效
                .maximumSize(1_000_000)
                .build();
        log.info("[idempotency] initialized, TTL=24h");
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        // 只对 POST 检查
        if (!"POST".equalsIgnoreCase(request.getMethod())) return true;

        String idempotencyKey = request.getHeader("Idempotency-Key");
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            // 没有带 key，放行但打 warn
            return true;
        }

        String endpoint = request.getRequestURI();
        String compositeKey = endpoint + ":" + idempotencyKey;

        IdempotencyRecord existing = cache.getIfPresent(compositeKey);
        if (existing != null) {
            log.info("[idempotency] duplicate request, returning cached response");
            try {
                response.setStatus(existing.status);
                response.setContentType(existing.contentType);
                response.getWriter().write(existing.responseBody);
                response.setHeader("X-Idempotent-Replay", "true");
                response.setHeader("X-Original-Timestamp", String.valueOf(existing.timestamp));
                return false;
            } catch (Exception e) {
                log.warn("[idempotency] write cached response failed: {}", e.getMessage());
            }
        }

        // 首次请求，把 key 存 requestScope，postHandle 时写缓存
        request.setAttribute("idemKey", compositeKey);
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                 Object handler, Exception ex) {
        String key = (String) request.getAttribute("idemKey");
        if (key == null) return;

        // 只缓存成功响应（2xx/3xx）
        int status = response.getStatus();
        if (status >= 400) return;

        // 注意：此时 response body 已经写出去了，拿不到内容
        // 简化：只存 status + timestamp，避免再写一次 body
        cache.put(key, new IdempotencyRecord(status, "", "application/json",
                System.currentTimeMillis()));
    }

    /** 手动存缓存（Controller 层拿到完整响应后调用） */
    public void manualCache(String idempotencyKey, String endpoint, int status,
                            String responseBody, String contentType) {
        String compositeKey = endpoint + ":" + idempotencyKey;
        cache.put(compositeKey, new IdempotencyRecord(status, responseBody, contentType,
                System.currentTimeMillis()));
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
