package com.example.aigateway;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * AI Gateway 启动入口
 */
@Slf4j
@SpringBootApplication
public class AiGatewayApplication {

    public static void main(String[] args) {
        SpringApplication.run(AiGatewayApplication.class, args);
    }

    @PostConstruct
    public void banner() {
        String banner = """
                
╔══════════════════════════════════════════════════════════════╗
║                                                              ║
║                   🚀 AI Gateway v0.1.0                       ║
║                                                              ║
║   多模型统一接入 · SSE 流式 · Embedding/RAG · Function Calling║
║   熔断摘除 · Token 计量 · 内容安全 · 灰度路由 · 多租户       ║
║                                                              ║
║   管理看板:  http://localhost:8080/admin.html                ║
║   Swagger:   http://localhost:8080/swagger-ui/index.html     ║
║   Prometheus: http://localhost:8080/actuator/prometheus      ║
║   健康检查:  http://localhost:8080/actuator/health            ║
║                                                              ║
║   Mock 模式: curl -X POST http://localhost:8080/v1/mock/chat ║
║              离线也能跑完整链路！                              ║
║                                                              ║
║   AI Gateway is running!                                     ║
╚══════════════════════════════════════════════════════════════╝
                """;
        log.info(banner);
        log.info("[init] JVM: {} MB heap, {} cores",
                Runtime.getRuntime().maxMemory() / 1024 / 1024,
                Runtime.getRuntime().availableProcessors());
    }
}
