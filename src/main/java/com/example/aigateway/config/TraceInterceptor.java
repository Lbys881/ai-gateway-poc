package com.example.aigateway.config;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.UUID;

/**
 * Trace 拦截器 - 每个请求自动生成/透传 Trace ID
 *
 * 面试话术:
 * "轻量版全链路追踪——从请求头提取 parent traceId，没有就生成一个。
 *  存到 request.setAttribute 和响应头 X-Trace-Id，前端 / 日志 / 监控系统都能拿到。
 *  生产接 SkyWalking 只需要加 Java Agent Jar（skywalking-agent.jar），
 *  零代码改动就能全链路追踪。"
 */
@Slf4j
@Component
public class TraceInterceptor implements HandlerInterceptor {

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        String traceId = request.getHeader("X-Trace-Id");
        if (traceId == null || traceId.isBlank()) {
            traceId = UUID.randomUUID().toString().replace("-", "");
        }
        request.setAttribute("traceId", traceId);
        response.setHeader("X-Trace-Id", traceId);
        return true;
    }
}
