package com.example.aigateway.service.tracing;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Trace 管理器 - 简化版（无 OTel 依赖，避免额外 Maven 包）
 *
 * 面试话术:
 * "生产接 SkyWalking / Jaeger 只需要加一个 Java Agent Jar，零代码改动。
 *  现在用 ThreadLocal 存 traceId 给日志打标，排查问题直接搜 traceId。"
 */
@Slf4j
@Component
public class TraceManager {

    public TraceManager() {
        log.info("[tracing] initialized (lightweight mode, SkyWalking attach at runtime)");
    }

    /** 生成新 traceId */
    public String newTraceId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    /** 获取当前 traceId */
    public String getCurrentTraceId() {
        return com.example.aigateway.common.TraceContext.get();
    }
}
