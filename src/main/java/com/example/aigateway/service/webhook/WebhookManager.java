package com.example.aigateway.service.webhook;

import lombok.extern.slf4j.Slf4j;
import okhttp3.*;
import org.springframework.stereotype.Component;

import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.TimeUnit;

/**
 * Webhook 管理器 - 异步事件推送
 *
 * 面试话术:
 * "三个保障：异步推送（不阻塞主链路）、指数退避重试（3 次，5s/25s/125s）、
 * HMAC-SHA256 签名防篡改。注册的时候带 secret，推送时算 signature 放请求头 X-Signature，
 * 客户验证通过才处理——防别人伪造请求调你 Webhook。
 *  超时 5s，客户 Webhook 慢就丢队列里重试，别把主链路拖住。"
 */
@Slf4j
@Component
public class WebhookManager {

    private final OkHttpClient httpClient;
    /** urlHash → WebhookConfig */
    private final Map<String, WebhookConfig> webhooks = new java.util.concurrent.ConcurrentHashMap<>();

    public WebhookManager() {
        this.httpClient = new OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(5, TimeUnit.SECONDS)
                .build();
    }

    /** 注册 */
    public void register(String url, String secret, List<String> events) {
        String hash = urlHash(url);
        webhooks.put(hash, new WebhookConfig(url, secret, events, System.currentTimeMillis()));
        log.info("[webhook] registered: hash={} url={} events={}", hash, url, events);
    }

    /** 推送事件（异步） */
    public void push(String event, Map<String, Object> payload) {
        long now = System.currentTimeMillis();
        Map<String, Object> wrapper = Map.of(
                "event", event,
                "timestamp", now,
                "data", payload
        );
        String body = toJson(wrapper);

        for (Map.Entry<String, WebhookConfig> e : webhooks.entrySet()) {
            WebhookConfig cfg = e.getValue();
            if (!cfg.events.contains(event) && !cfg.events.contains("*")) continue;
            asyncPost(cfg, body);
        }
    }

    /** 手动触发（测试用） */
    public boolean trigger(String urlHash, String event, Map<String, Object> payload) {
        WebhookConfig cfg = webhooks.get(urlHash);
        if (cfg == null) return false;
        String body = toJson(Map.of("event", event, "timestamp", System.currentTimeMillis(), "data", payload));
        return syncPost(cfg, body);
    }

    public void delete(String urlHash) {
        webhooks.remove(urlHash);
        log.info("[webhook] deleted: {}", urlHash);
    }

    public Map<String, Object> list() {
        Map<String, Object> result = new LinkedHashMap<>();
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map.Entry<String, WebhookConfig> e : webhooks.entrySet()) {
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("hash", e.getKey());
            one.put("url", e.getValue().url);
            one.put("events", e.getValue().events);
            one.put("hasSecret", !e.getValue().secret.isBlank());
            list.add(one);
        }
        result.put("webhooks", list);
        return result;
    }

    private void asyncPost(WebhookConfig cfg, String body) {
        new Thread(() -> {
            try {
                int delay = 1;
                for (int attempt = 1; attempt <= 3; attempt++) {
                    if (syncPost(cfg, body)) return;
                    Thread.sleep(delay * 1000);
                    delay *= 5;  // 1s, 5s, 25s
                }
                log.warn("[webhook] all retries failed: url={}", cfg.url);
            } catch (Exception e) {
                log.warn("[webhook] send error: {}", e.getMessage());
            }
        }, "webhook-sender-" + System.currentTimeMillis()).start();
    }

    private boolean syncPost(WebhookConfig cfg, String body) {
        try {
            Request.Builder reqBuilder = new Request.Builder()
                    .url(cfg.url)
                    .addHeader("Content-Type", "application/json")
                    .addHeader("X-AI-Gateway-Event", "")
                    .addHeader("X-Delivery-Id", UUID.randomUUID().toString())
                    .post(RequestBody.create(body, MediaType.parse("application/json")));

            // HMAC-SHA256 签名
            if (!cfg.secret.isBlank()) {
                String sig = hmacSha256(body, cfg.secret);
                reqBuilder.addHeader("X-Signature", "sha256=" + sig);
            }

            try (Response resp = httpClient.newCall(reqBuilder.build()).execute()) {
                boolean ok = resp.isSuccessful();
                if (!ok) log.warn("[webhook] failed status={} url={}", resp.code(), cfg.url);
                return ok;
            }
        } catch (Exception e) {
            log.warn("[webhook] send exception: {}", e.getMessage());
            return false;
        }
    }

    private static String urlHash(String url) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] h = md.digest(url.getBytes());
            StringBuilder sb = new StringBuilder();
            for (byte b : h) sb.append(String.format("%02x", b));
            return sb.substring(0, 16);
        } catch (Exception e) {
            return url.replaceAll("[^a-z0-9]", "");
        }
    }

    private static String hmacSha256(String body, String secret) {
        try {
            javax.crypto.spec.SecretKeySpec keySpec = new javax.crypto.spec.SecretKeySpec(
                    secret.getBytes(), "HmacSHA256");
            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(keySpec);
            byte[] result = mac.doFinal(body.getBytes());
            StringBuilder sb = new StringBuilder();
            for (byte b : result) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static String toJson(Map<String, Object> m) {
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(m);
        } catch (Exception e) { return "{}"; }
    }

    public record WebhookConfig(String url, String secret, List<String> events, long createdAt) {}
}
