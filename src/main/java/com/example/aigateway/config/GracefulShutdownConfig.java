package com.example.aigateway.config;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 优雅停机 - 等待进行中的请求处理完再关闭
 *
 * 面试话术:
 * "SIGTERM 不能直接杀——线上正在处理的 100 个请求会丢失，Token 扣费乱账。
 *  优雅停机三步走：
 *  1. 停止接收新请求（Tomcat 关闭 accept）
 *  2. 等待进行中的请求处理完（默认 30s 超时）
 *  3. 关闭资源（OkHttp 连接池 / SQLite 连接 / 线程池）
 *  Spring Boot Actuator 也能调 `/actuator/shutdown`。"
 */
@Slf4j
@Configuration
public class GracefulShutdownConfig {

    private final AtomicInteger inFlightRequests = new AtomicInteger(0);
    private volatile boolean shuttingDown = false;

    /** 请求进来时 +1 */
    public void requestStart() {
        inFlightRequests.incrementAndGet();
    }

    /** 请求处理完 -1 */
    public void requestEnd() {
        inFlightRequests.decrementAndGet();
    }

    /** 是否正在停机中（给网关逻辑判断是否接新请求） */
    public boolean isShuttingDown() {
        return shuttingDown;
    }

    @PreDestroy
    public void shutdown() {
        shuttingDown = true;
        log.warn("[shutdown] Graceful shutdown started, in-flight requests: {}",
                inFlightRequests.get());

        // 等待最多 30 秒让进行中的请求处理完
        int maxWaitSec = 30;
        int waitedSec = 0;
        while (inFlightRequests.get() > 0 && waitedSec < maxWaitSec) {
            try {
                TimeUnit.SECONDS.sleep(1);
                waitedSec++;
                log.info("[shutdown] waiting... in-flight: {}, waited: {}s",
                        inFlightRequests.get(), waitedSec);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }

        if (inFlightRequests.get() > 0) {
            log.warn("[shutdown] {} requests still pending after {}s timeout",
                    inFlightRequests.get(), maxWaitSec);
        } else {
            log.info("[shutdown] all requests drained cleanly");
        }

        log.info("[shutdown] Graceful shutdown complete");
    }
}
