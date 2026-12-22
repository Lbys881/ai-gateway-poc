package com.example.aigateway.service.tenant;

import com.example.aigateway.service.auth.ApiKeyManager;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 多租户上下文 - 每次请求自动注入租户信息
 *
 * 面试话术:
 * "企业 SaaS 必备——一个网关服务服务多个客户，每个客户独立的 Provider 配置、限流额度、Token 用量。
 *  我这个简化版用 ThreadLocal 存租户上下文（tenantId / tenantName / provider 白名单），
 *  从 API Key 关联租户信息。每个租户可以：
 *  - 配置独立的 Provider 列表（租户 A 用 DeepSeek，租户 B 用通义）
 *  - 设置独立的 QPS 限额（免费租户 5 QPS，企业租户 500 QPS）
 *  - 独立统计 Token 消耗（后台报表按租户聚合）
 *  生产接 Postgres Row Level Security，查询时自动加 tenant_id 过滤。"
 */
@Slf4j
@Component
public class TenantContext {

    /** 租户缓存 */
    private final Map<String, TenantRecord> tenants = new ConcurrentHashMap<>();
    /** tenantId → Provider 白名单 */
    private final Map<String, Set<String>> tenantProviders = new ConcurrentHashMap<>();

    /** 当前请求的租户（ThreadLocal） */
    private final ThreadLocal<TenantRecord> currentTenant = new ThreadLocal<>();

    public TenantContext() {
        // 默认租户
        registerTenant(TenantRecord.DEFAULT);
    }

    public void registerTenant(TenantRecord tenant) {
        tenants.put(tenant.id(), tenant);
        tenantProviders.put(tenant.id(), tenant.allowedProviders());
        log.info("[tenant] registered: id={} name={}", tenant.id(), tenant.name());
    }

    /** 从 API Key 设置租户上下文 */
    public void setFromApiKey(ApiKeyManager.ApiKeyRecord apiKey) {
        // 简化：所有 Key 先归到 default 租户
        TenantRecord tenant = tenantFor(apiKey.owner());
        currentTenant.set(tenant);
        log.debug("[tenant] set context: id={} keyOwner={}", tenant.id(), apiKey.owner());
    }

    /** 设置租户上下文 */
    public void set(String tenantId) {
        TenantRecord tenant = tenants.getOrDefault(tenantId, TenantRecord.DEFAULT);
        currentTenant.set(tenant);
    }

    /** 清除上下文 */
    public void clear() {
        currentTenant.remove();
    }

    /** 获取当前租户 */
    public TenantRecord get() {
        TenantRecord t = currentTenant.get();
        return t != null ? t : TenantRecord.DEFAULT;
    }

    /** 检查 Provider 是否对当前租户可用 */
    public boolean isProviderAllowed(String providerName) {
        TenantRecord tenant = get();
        Set<String> allowed = tenantProviders.getOrDefault(tenant.id(), Set.of());
        if (allowed.isEmpty()) return true;  // 空表示不限
        return allowed.contains(providerName);
    }

    private TenantRecord tenantFor(String owner) {
        // 根据 owner 匹配租户
        for (TenantRecord t : tenants.values()) {
            if (t.name().equalsIgnoreCase(owner) || t.id().equalsIgnoreCase(owner)) {
                return t;
            }
        }
        return TenantRecord.DEFAULT;
    }

    public Map<String, Object> getTenantList() {
        Map<String, Object> result = new LinkedHashMap<>();
        List<Map<String, Object>> list = new ArrayList<>();
        for (TenantRecord t : tenants.values()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", t.id());
            row.put("name", t.name());
            row.put("maxQps", t.maxQps());
            row.put("providerCount", t.allowedProviders().size());
            list.add(row);
        }
        result.put("tenants", list);
        result.put("default", TenantRecord.DEFAULT.id());
        return result;
    }

    public record TenantRecord(String id, String name, int maxQps, Set<String> allowedProviders) {
        public static final TenantRecord DEFAULT = new TenantRecord(
                "default", "Default Tenant", 50, Set.of());

        public static TenantRecord of(String id, String name, int maxQps, String... providers) {
            return new TenantRecord(id, name, maxQps, new HashSet<>(List.of(providers)));
        }
    }
}
