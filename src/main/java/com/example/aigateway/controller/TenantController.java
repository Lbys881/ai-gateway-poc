package com.example.aigateway.controller;

import com.example.aigateway.common.ApiResponse;
import com.example.aigateway.common.ErrorCode;
import com.example.aigateway.service.tenant.TenantContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.*;

/**
 * 租户管理端点
 */
@Slf4j
@RestController
@RequestMapping("/v1/admin/tenants")
public class TenantController {

    private final TenantContext tenantContext;

    public TenantController(TenantContext tenantContext) {
        this.tenantContext = tenantContext;
    }

    /** 列表 */
    @GetMapping
    public ResponseEntity<ApiResponse<Object>> list() {
        return ResponseEntity.ok(ApiResponse.ok(tenantContext.getTenantList()));
    }

    /** 创建租户 */
    @PostMapping
    public ResponseEntity<ApiResponse<Object>> create(@RequestBody Map<String, Object> body) {
        String id = (String) body.get("id");
        String name = (String) body.get("name");
        Integer maxQps = (Integer) body.getOrDefault("maxQps", 50);
        @SuppressWarnings("unchecked")
        List<String> providers = (List<String>) body.getOrDefault("providers", List.of());

        if (id == null || id.isBlank()) {
            return ResponseEntity.badRequest()
                    .body(ApiResponse.error(ErrorCode.PARAM_MISSING, "tenant id is required"));
        }

        TenantContext.TenantRecord tenant = TenantContext.TenantRecord.of(
                id, name, maxQps, providers.toArray(new String[0]));
        tenantContext.registerTenant(tenant);

        return ResponseEntity.ok(ApiResponse.ok(Map.of("tenant", id, "status", "created")));
    }
}
