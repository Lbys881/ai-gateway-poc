package com.example.aigateway;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * AI Gateway PoC 启动类
 *
 * 启动: mvn spring-boot:run
 * 访问: http://localhost:8080/v1/chat/completions
 */
@SpringBootApplication
public class AiGatewayApplication {

    public static void main(String[] args) {
        SpringApplication.run(AiGatewayApplication.class, args);
    }
}
