package com.example.aigateway.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Contact;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.License;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.Components;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * OpenAPI 3.0 / Swagger 配置
 *
 * 访问: http://localhost:8080/swagger-ui/index.html
 */
@Configuration
public class OpenApiConfig {

    @Bean
    public OpenAPI customOpenAPI() {
        return new OpenAPI()
                .info(new Info()
                        .title("AI Gateway API")
                        .version("0.1.0")
                        .description("""
                                ## AI Gateway - 多模型统一接入平台
                                
                                Spring Boot 3.2 自研，参考 One API 架构。
                                
                                ### 核心能力
                                - ✅ 多 Provider 加权路由 + Resilience4j 熔断摘除
                                - ✅ OpenAI 兼容 `/v1/chat/completions` (同步 + SSE 流式)
                                - ✅ Embedding 端点 `/v1/embeddings`
                                - ✅ RAG 语义检索（内存向量存储 + 余弦相似度）
                                - ✅ Function Calling / Agent 自动循环
                                - ✅ Token 计量审计（SQLite）
                                - ✅ JWT + API Key 双模式鉴权
                                - ✅ Prometheus 监控指标
                                
                                ### 快速开始
                                ```bash
                                # Chat
                                curl -X POST http://localhost:8080/v1/chat/completions \\
                                  -H "Authorization: Bearer sk-xxx" \\
                                  -H "Content-Type: application/json" \\
                                  -d '{"model":"deepseek-chat","messages":[{"role":"user","content":"ping"}]}'
                                
                                # 管理看板
                                open http://localhost:8080/admin.html
                                ```
                                """)
                        .contact(new Contact()
                                .name("AI Gateway Team")
                                .email("team@ai-gateway.dev"))
                        .license(new License()
                                .name("MIT License")
                                .url("https://opensource.org/licenses/MIT")))
                .components(new Components()
                        .addSecuritySchemes("bearerAuth",
                                new SecurityScheme()
                                        .type(SecurityScheme.Type.HTTP)
                                        .scheme("bearer")
                                        .bearerFormat("JWT or API Key")
                                        .description("Bearer Token (JWT 或 API Key)")))
                .addSecurityItem(new SecurityRequirement().addList("bearerAuth"));
    }
}
