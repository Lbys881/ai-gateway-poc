package com.example.aigateway.config;

import com.example.aigateway.common.ApiResponse;
import com.example.aigateway.common.ErrorCode;
import com.example.aigateway.service.security.BlockedContentException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * 全局异常处理 - 所有 Controller 的异常统一被这里兜住
 *
 * 面试话术:
 * "@RestControllerAdvice + @ExceptionHandler 是 Spring Boot 全局异常处理的标准玩法。
 *  所有 Controller 里 throw 的异常都会被这里接住，映射成标准化的 ApiResponse。
 *  好处有三个：
 *  1. Controller 里只写业务逻辑，不用 try-catch
 *  2. 所有错误统一格式（code + message + traceId + hint）
 *  3. 监控系统按 ErrorCode 聚合，一键看到 Top N 高频错误"
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiResponse<Object>> handleIllegalArg(IllegalArgumentException e) {
        log.warn("[exception] IllegalArgumentException: {}", e.getMessage());
        return ResponseEntity
                .badRequest()
                .body(ApiResponse.error(ErrorCode.PARAM_INVALID, e.getMessage()));
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<ApiResponse<Object>> handleIllegalState(IllegalStateException e) {
        log.warn("[exception] IllegalStateException: {}", e.getMessage());
        ErrorCode code = e.getMessage().contains("circuit") ?
                ErrorCode.PROVIDER_CIRCUIT_OPEN : ErrorCode.ALL_PROVIDERS_UNAVAILABLE;
        return ResponseEntity
                .status(code.getHttpStatus())
                .body(ApiResponse.error(code, e.getMessage()));
    }

    @ExceptionHandler(java.net.ConnectException.class)
    public ResponseEntity<ApiResponse<Object>> handleConnect(java.net.ConnectException e) {
        log.error("[exception] ConnectException: {}", e.getMessage());
        return ResponseEntity
                .status(ErrorCode.PROVIDER_HTTP_ERROR.getHttpStatus())
                .body(ApiResponse.error(ErrorCode.PROVIDER_HTTP_ERROR, "upstream provider unreachable"));
    }

    @ExceptionHandler(BlockedContentException.class)
    public ResponseEntity<ApiResponse<Object>> handleBlocked(BlockedContentException e) {
        log.warn("[exception] content blocked: {}", e.getMessage());
        return ResponseEntity
                .status(ErrorCode.CONTENT_BLOCKED.getHttpStatus())
                .body(ApiResponse.error(ErrorCode.CONTENT_BLOCKED, e.getKeyword()));
    }

    /** 静态资源不存在（比如浏览器自动请求 favicon.ico）→ 404，不打 ERROR 堆栈 */
    @ExceptionHandler(org.springframework.web.servlet.resource.NoResourceFoundException.class)
    public ResponseEntity<ApiResponse<Object>> handleNoResource(
            org.springframework.web.servlet.resource.NoResourceFoundException e) {
        log.debug("[exception] resource not found: {}", e.getMessage());
        return ResponseEntity.status(404)
                .body(ApiResponse.error(ErrorCode.PARAM_INVALID, "resource not found"));
    }

    /** 请求方法不支持（比如浏览器直接 GET 一个 POST 接口）→ 405 */
    @ExceptionHandler(org.springframework.web.HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiResponse<Object>> handleMethodNotSupported(
            org.springframework.web.HttpRequestMethodNotSupportedException e) {
        log.warn("[exception] method not supported: {}", e.getMessage());
        return ResponseEntity.status(405)
                .body(ApiResponse.error(ErrorCode.PARAM_INVALID, e.getMessage()));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Object>> handleGeneric(Exception e) {
        log.error("[exception] unhandled: ", e);
        return ResponseEntity
                .status(ErrorCode.SYSTEM_ERROR.getHttpStatus())
                .body(ApiResponse.error(ErrorCode.SYSTEM_ERROR, e.getMessage()));
    }
}
