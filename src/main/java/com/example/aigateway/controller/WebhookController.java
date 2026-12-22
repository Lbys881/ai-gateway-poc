package com.example.aigateway.controller;

import com.example.aigateway.common.ApiResponse;
import com.example.aigateway.common.ErrorCode;
import com.example.aigateway.service.webhook.WebhookManager;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * Webhook 管理端点 - 订阅 AI 事件回调
 *
 * 面试话术:
 * "Webhook 是现代平台的标配——企业客户不想轮询状态，注册个 URL 等回调。
 *  支持三类事件：call.completed（调用完成）、circuit_breaker.change（熔断状态变化）、
 *  rate_limit.hit（限流命中）。Webhook Manager 用 OkHttp 异步 POST，
 *  带 3 次指数退避重试 + HMAC-SHA256 签名防篡改 + 超时 5s。
 *  面试说清楚这个：和 GitHub Webhook / Stripe Webhook 是同一个模式。"
 */
@Slf4j
@RestController
@RequestMapping("/v1/admin/webhooks")
public class WebhookController {

    private final WebhookManager webhookManager;

    public WebhookController(WebhookManager webhookManager) {
        this.webhookManager = webhookManager;
    }

    /** 注册 Webhook */
    @PostMapping
    public ResponseEntity<ApiResponse<Object>> register(@RequestBody Map<String, Object> body) {
        String url = (String) body.get("url");
        String secret = (String) body.getOrDefault("secret", "");
        @SuppressWarnings("unchecked")
        java.util.List<String> events = (java.util.List<String>) body.getOrDefault("events",
                java.util.List.of("call.completed"));

        if (url == null || url.isBlank()) {
            return ResponseEntity.badRequest().body(ApiResponse.error(
                    com.example.aigateway.common.ErrorCode.PARAM_MISSING, "url required"));
        }

        webhookManager.register(url, secret, events);
        return ResponseEntity.ok(ApiResponse.ok(Map.of("registered", true, "url", url, "events", events)));
    }

    /** 列表 */
    @GetMapping
    public ResponseEntity<ApiResponse<Object>> list() {
        return ResponseEntity.ok(ApiResponse.ok(webhookManager.list()));
    }

    /** 删除 */
    @DeleteMapping("/{urlHash}")
    public ResponseEntity<ApiResponse<Object>> delete(@PathVariable String urlHash) {
        webhookManager.delete(urlHash);
        return ResponseEntity.ok(ApiResponse.ok(Map.of("deleted", true)));
    }

    /** 手动触发一次测试回调 */
    @PostMapping("/{urlHash}/test")
    public ResponseEntity<ApiResponse<Object>> test(@PathVariable String urlHash) {
        boolean ok = webhookManager.trigger(urlHash, "test", Map.of("message", "webhook test from AI Gateway"));
        return ResponseEntity.ok(ApiResponse.ok(Map.of("triggered", ok)));
    }
}
