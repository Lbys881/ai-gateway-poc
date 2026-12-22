package com.example.aigateway.common;

/**
 * Trace 占位符 - 给 ErrorCode 引用（避免循环依赖）
 */
public class TraceManagerPlaceholder {
    public static String getTraceId() {
        return TraceContext.get();
    }
}
