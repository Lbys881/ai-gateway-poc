package com.example.aigateway.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.util.ArrayList;
import java.util.List;

/**
 * AI Provider 配置 - 对应 application.yml 里的 ai.providers
 *
 * 面试话术:
 * "每个 provider 包含 base-url、api-key、支持的模型列表和权重。
 *  启动时通过 @ConfigurationProperties 绑定到这个类，
 *  路由层按 weight 做简单的加权随机，provider 挂了就自动 fallback 到下一个。"
 */
@Data
@Configuration
@ConfigurationProperties(prefix = "ai")
public class ProviderProperties {

    private List<Provider> providers = new ArrayList<>();

    @Data
    public static class Provider {
        /** 内部标识，如 "deepseek" */
        private String name;
        /** 上游 base URL，如 https://api.deepseek.com */
        private String baseUrl;
        /** API Key */
        private String apiKey;
        /** 支持的模型列表 */
        private List<String> models = new ArrayList<>();
        /** 路由权重 */
        private int weight = 100;
        /** 是否启用 */
        private boolean enabled = true;
    }
}
