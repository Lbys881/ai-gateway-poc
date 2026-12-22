package com.example.aigateway.common;

/**
 * Trace ID 管理 - 简化版，不用 OTel 依赖
 *
 * 面试话术:
 * "ThreadLocal 存当前请求的 traceId，所有层都能拿到。
 *  Controller / Service / Provider 日志里自动带上 traceId，
 *  线上 grep traceId 就能串起来一个请求的完整链路。"
 */
public class TraceContext {
    private static final ThreadLocal<String> TRACE_ID = new ThreadLocal<>();

    public static void set(String traceId) {
        TRACE_ID.set(traceId);
    }

    public static String get() {
        String id = TRACE_ID.get();
        return id != null ? id : "no-trace";
    }

    public static void clear() {
        TRACE_ID.remove();
    }
}
