package com.example.aigateway.common;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;

import java.util.NoSuchElementException;

/**
 * 完整错误码体系 - 标准化 API 响应
 *
 * 面试话术:
 * "大厂 API 一定会有完整错误码体系——前端按错误码做差异化提示，
 *  监控系统按错误码聚合报警，SRE 排障直接搜错误码。
 *  我这套参考 Alibaba Sentinel + One API 的设计：
 *  5 位错误码，前 2 位模块（01=路由 02=Provider 03=限流 04=鉴权...），
 *  后 3 位具体错误。每个错误码有 HTTP 状态码、用户提示文案、内部排查建议。"
 */
@Slf4j
@Getter
public enum ErrorCode {

    // ==================== 系统级 10xxx ====================
    SYSTEM_ERROR(10000, 500, "系统内部错误", "检查日志 / 联系维护者"),
    SERVICE_UNAVAILABLE(10001, 503, "服务暂不可用", "检查健康端点 / 等待恢复"),
    GATEWAY_TIMEOUT(10002, 504, "网关超时", "上游 Provider 响应超时，检查超时配置"),

    // ==================== 路由层 20xxx ====================
    MODEL_NOT_SUPPORTED(20001, 400, "该模型没有可用的 Provider", "检查 Provider 配置中是否包含此模型"),
    PROVIDER_CIRCUIT_OPEN(20002, 503, "所有 Provider 熔断中，请稍后重试", "查看熔断状态 / 等待自动恢复 / 手动刷新配置"),
    PROVIDER_NOT_ENABLED(20003, 400, "Provider 已禁用", "在管理后台启用 Provider"),
    ALL_PROVIDERS_UNAVAILABLE(20004, 503, "所有 Provider 不可用", "检查上游 API Key / 网络连通性"),

    // ==================== Provider 层 21xxx ====================
    PROVIDER_HTTP_ERROR(21001, 502, "Provider HTTP 错误", "查看具体 statusCode 和 errorMsg"),
    PROVIDER_AUTH_FAILED(21002, 401, "Provider 鉴权失败", "检查 Provider API Key 是否过期 / 余额是否充足"),
    PROVIDER_QUOTA_EXCEEDED(21003, 429, "Provider 额度耗尽", "充值 / 切换到备用 Provider"),
    PROVIDER_RATE_LIMITED(21004, 429, "Provider 限流", "降低 QPS / 等待 Provider 限流窗口重置"),

    // ==================== 限流层 30xxx ====================
    RATE_LIMIT_EXCEEDED(30001, 429, "调用频率超限", "等待 1 秒后重试 / 申请更高 QPS"),
    RATE_LIMIT_KEY_DISABLED(30002, 403, "API Key 已禁用", "联系管理员启用"),

    // ==================== 鉴权层 40xxx ====================
    AUTH_KEY_INVALID(40001, 401, "API Key 无效", "检查 Key 是否正确 / 是否已被删除"),
    AUTH_KEY_NOT_FOUND(40002, 401, "API Key 不存在", "先创建 API Key"),
    AUTH_KEY_EXPIRED(40003, 401, "API Key 已过期", "申请新 Key"),
    AUTH_JWT_INVALID(40004, 401, "JWT 无效", "重新登录获取新 Token"),
    AUTH_JWT_EXPIRED(40005, 401, "JWT 已过期", "刷新 Token"),

    // ==================== Token 计费层 50xxx ====================
    INSUFFICIENT_BALANCE(50001, 402, "余额不足，请充值后再调用", "去钱包充值"),
    MONTHLY_LIMIT_EXCEEDED(50002, 402, "本月 Token 额度已用完", "下月自动重置 / 申请更高额度"),

    // ==================== RAG 层 60xxx ====================
    RAG_EMPTY_STORE(60001, 404, "向量库为空，请先入库文档", "调用 /v1/rag/ingest 入库"),
    RAG_EMBEDDING_FAILED(60002, 502, "Embedding 调用失败", "检查 Embedding 模型是否有对应 Provider"),

    // ==================== Function Calling 层 70xxx ====================
    FUNCTION_NOT_FOUND(70001, 400, "工具不存在", "确认工具名称"),
    FUNCTION_EXECUTION_FAILED(70002, 500, "工具执行失败", "查看具体工具错误信息"),
    AGENT_MAX_ROUNDS_EXCEEDED(70003, 400, "Agent 循环超过最大轮次", "可能需要人工介入 / 简化任务"),

    // ==================== 会话层 80xxx ====================
    CONVERSATION_NOT_FOUND(80001, 404, "会话不存在", "检查 conversationId"),
    CONVERSATION_DELETED(80002, 410, "会话已删除", "创建新会话"),

    // ==================== 参数层 90xxx ====================
    PARAM_INVALID(90001, 400, "参数无效", "检查必填参数 / 类型是否正确"),
    PARAM_MISSING(90002, 400, "缺少必填参数", "补齐必填参数"),
    PARAM_TOO_LARGE(90003, 413, "请求体过大", "拆分请求 / 缩短内容"),

    // ==================== 内容安全层 91xxx ====================
    CONTENT_BLOCKED(91001, 403, "内容安全检查未通过", "请修改敏感内容后重试"),
    CONTENT_BLOCKED_KEYWORD(91002, 403, "检测到敏感词", "移除关键词后重试"),

    // ==================== 多租户层 92xxx ====================
    TENANT_NOT_FOUND(92001, 404, "租户不存在", "检查租户 ID"),
    TENANT_DISABLED(92002, 403, "租户已禁用", "联系管理员启用");

    private final int code;
    private final int httpStatus;
    private final String userMessage;
    private final String hint;

    ErrorCode(int code, int httpStatus, String userMessage, String hint) {
        this.code = code;
        this.httpStatus = httpStatus;
        this.userMessage = userMessage;
        this.hint = hint;
    }

    /** 构造标准错误响应 */
    public ErrorResponse response(Object extra) {
        return new ErrorResponse(code, httpStatus, userMessage, hint, extra);
    }

    public ErrorResponse response() {
        return response(null);
    }

    /** 从异常找对应错误码 */
    public static ErrorCode fromException(Exception e) {
        if (e instanceof NoSuchElementException) return MODEL_NOT_SUPPORTED;
        if (e instanceof IllegalArgumentException) return PARAM_INVALID;
        if (e instanceof IllegalStateException) return PROVIDER_CIRCUIT_OPEN;
        return SYSTEM_ERROR;
    }

    @Getter
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class ErrorResponse {
        private final int code;
        private final int httpStatus;
        private final String message;
        private final String hint;
        private final Object extra;
        private final String timestamp;
        private final String traceId;

        public ErrorResponse(int code, int httpStatus, String message, String hint, Object extra) {
            this.code = code;
            this.httpStatus = httpStatus;
            this.message = message;
            this.hint = hint;
            this.extra = extra;
            this.timestamp = java.time.Instant.now().toString();
            this.traceId = TraceManagerPlaceholder.getTraceId();
        }
    }
}
