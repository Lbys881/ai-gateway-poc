package com.example.aigateway.controller;

import com.example.aigateway.service.auth.ApiKeyManager;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * API Key 管理端点
 *
 * 面试话术:
 * "Key 存 SQLite、存 hash 不存明文。只在创建时返回一次明文 Key，之后列表接口只返回前缀。
 *  内置余额字段可以直接做 Token 计费——调用时按模型单价扣费，余额不足自动拒绝。"
 */
@Slf4j
@RestController
@RequestMapping("/v1/admin/apikeys")
public class ApiKeyController {

    private final ApiKeyManager apiKeyManager;

    public ApiKeyController(ApiKeyManager apiKeyManager) {
        this.apiKeyManager = apiKeyManager;
    }

    /** 创建 Key */
    @PostMapping
    public ResponseEntity<?> create(@RequestBody Map<String, Object> body) {
        String owner = (String) body.getOrDefault("owner", "unnamed");
        int qpsLimit = (Integer) body.getOrDefault("qpsLimit", 10);
        int tokenLimit = (Integer) body.getOrDefault("tokenLimit", 100000);
        double balance = (Double) body.getOrDefault("balance", 100.0);

        String plainKey = apiKeyManager.createKey(owner, qpsLimit, tokenLimit, balance);
        return ResponseEntity.ok(Map.of(
                "message", "key created, copy it now - this is the ONLY time it will be shown",
                "apiKey", plainKey,
                "owner", owner
        ));
    }

    /** 列表（脱敏） */
    @GetMapping
    public ResponseEntity<?> list() {
        List<Map<String, Object>> keys = apiKeyManager.listAll();
        return ResponseEntity.ok(Map.of("keys", keys, "count", keys.size()));
    }

    /** 设置启用/禁用 */
    @PutMapping("/{id}/enabled")
    public ResponseEntity<?> setEnabled(@PathVariable int id, @RequestBody Map<String, Boolean> body) {
        boolean enabled = Boolean.TRUE.equals(body.get("enabled"));
        apiKeyManager.setEnabled(id, enabled);
        return ResponseEntity.ok(Map.of("id", id, "enabled", enabled));
    }

    /** 删除 */
    @DeleteMapping("/{id}")
    public ResponseEntity<?> delete(@PathVariable int id) {
        apiKeyManager.delete(id);
        return ResponseEntity.ok(Map.of("message", "deleted", "id", id));
    }
}
