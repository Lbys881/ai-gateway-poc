package com.example.aigateway.service.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.annotation.PostConstruct;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;

/**
 * JWT 鉴权拦截器 - JWT + API Key 双模式
 *
 * 面试话术:
 * "HandlerInterceptor + JWT（jjwt 库）。支持两种鉴权方式：
 *  1. Bearer API Key（查 SQLite api_key 表），适合服务间调用
 *  2. Bearer JWT Token（内部签发），适合前端用户登录场景
 *  签发 JWT 用 HS256 对称加密，密钥从环境变量读。
 *  验证逻辑在 preHandle：先判断 Bearer 前缀，长度 < 20 当 API Key 查库，
 *  长度 ≥ 20 当 JWT 验签。通过后把 ApiKeyRecord 放进 request.setAttribute，
 *  Controller 层直接取。"
 */
@Slf4j
@Component
public class AuthInterceptor implements HandlerInterceptor {

    private final ApiKeyManager apiKeyManager;
    private final ObjectMapper mapper;

    @Value("${jwt.secret:ai-gateway-poc-dev-secret-key-change-in-production-32-bytes!!}")
    private String jwtSecret;

    @Value("${jwt.expiration-hours:24}")
    private long jwtExpirationHours;

    private SecretKey secretKey;

    public AuthInterceptor(ApiKeyManager apiKeyManager) {
        this.apiKeyManager = apiKeyManager;
        this.mapper = new ObjectMapper();
    }

    @PostConstruct
    public void init() {
        this.secretKey = Keys.hmacShaKeyFor(jwtSecret.getBytes(StandardCharsets.UTF_8));
        log.info("[auth] interceptor initialized");
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        String authHeader = request.getHeader("Authorization");

        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            // 匿名访问（限 QPS 较低）
            request.setAttribute("apiKeyRecord", ApiKeyManager.ANONYMOUS);
            return true;
        }

        String token = authHeader.substring(7).trim();

        try {
            if (token.length() < 50) {
                // 短 token → 当 API Key 查库
                ApiKeyManager.ApiKeyRecord record = apiKeyManager.verify(token);
                if (record == null) {
                    writeUnauthorized(response, "invalid api key");
                    return false;
                }
                request.setAttribute("apiKeyRecord", record);
                request.setAttribute("apiKey", token);
                return true;
            } else {
                // 长 token → 当 JWT 验签
                Claims claims = Jwts.parser()
                        .verifyWith(secretKey)
                        .build()
                        .parseSignedClaims(token)
                        .getPayload();

                String apiKey = claims.get("apiKey", String.class);
                ApiKeyManager.ApiKeyRecord record = apiKeyManager.verify(apiKey);
                if (record == null) {
                    writeUnauthorized(response, "jwt contains invalid api key");
                    return false;
                }
                request.setAttribute("apiKeyRecord", record);
                request.setAttribute("jwtSubject", claims.getSubject());
                return true;
            }
        } catch (Exception e) {
            log.warn("[auth] verification failed: {}", e.getMessage());
            writeUnauthorized(response, "token verification failed");
            return false;
        }
    }

    /** 签发 JWT */
    public String issueJwt(String apiKey, String subject, Map<String, Object> extraClaims) {
        Map<String, Object> claims = new HashMap<>();
        claims.put("apiKey", apiKey);
        claims.putAll(extraClaims != null ? extraClaims : Map.of());

        long now = System.currentTimeMillis();
        return Jwts.builder()
                .claims(claims)
                .subject(subject)
                .issuedAt(new Date(now))
                .expiration(new Date(now + jwtExpirationHours * 3600 * 1000))
                .signWith(secretKey)
                .compact();
    }

    private void writeUnauthorized(HttpServletResponse response, String msg) throws Exception {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write(mapper.writeValueAsString(Map.of("error", "unauthorized", "detail", msg)));
    }
}
