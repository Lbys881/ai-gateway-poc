package com.example.aigateway.common;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Getter;

/**
 * 标准化 API 响应包装 - 所有端点统一用这个
 *
 * 面试话术:
 * "大厂 API 必有统一响应包装——前端不用猜每个接口返回什么结构，
 *  监控系统也能按 code 聚合。success 字段标成功，data 装业务数据，
 *  error 字段装 ErrorCode 的 ErrorResponse。traceId 每次都带，
 *  线上排障直接搜这个 ID 就能串起来 SkyWalking 的完整链路。"
 */
@Getter
@JsonInclude(JsonInclude.Include.NON_NULL)
public class ApiResponse<T> {

    private final boolean success;
    private final int httpStatus;
    private final T data;
    private final ErrorCode.ErrorResponse error;
    private final String traceId;
    private final String timestamp;

    private ApiResponse(boolean success, int httpStatus, T data,
                        ErrorCode.ErrorResponse error) {
        this.success = success;
        this.httpStatus = httpStatus;
        this.data = data;
        this.error = error;
        this.traceId = TraceManagerPlaceholder.getTraceId();
        this.timestamp = java.time.Instant.now().toString();
    }

    /** 成功响应 */
    public static <T> ApiResponse<T> ok(T data) {
        return new ApiResponse<>(true, 200, data, null);
    }

    /** 成功响应（带 HTTP 状态码） */
    public static <T> ApiResponse<T> ok(T data, int httpStatus) {
        return new ApiResponse<>(true, httpStatus, data, null);
    }

    /** 错误响应 */
    public static ApiResponse<Object> error(ErrorCode code) {
        return new ApiResponse<>(false, code.getHttpStatus(), null, code.response());
    }

    /** 错误响应（带额外上下文） */
    public static ApiResponse<Object> error(ErrorCode code, Object extra) {
        return new ApiResponse<>(false, code.getHttpStatus(), null, code.response(extra));
    }

    /** 错误响应（自定义 message） */
    public static ApiResponse<Object> error(ErrorCode code, String customMessage) {
        ErrorCode.ErrorResponse base = code.response();
        ErrorCode.ErrorResponse custom = new ErrorCode.ErrorResponse(
                base.getCode(), base.getHttpStatus(), customMessage, base.getHint(), null);
        return new ApiResponse<>(false, code.getHttpStatus(), null, custom);
    }
}
