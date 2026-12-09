package com.example.aigateway.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.CorsFilter;

/**
 * 跨域配置 - 允许前端测试页面直接访问
 *
 * 面试话术:
 * "CORS 是浏览器安全机制——file:// 或 http://localhost 的页面
 *  调另一个端口的后端会被拦。PoC 阶段直接全开，生产环境白名单收紧。"
 */
@Configuration
public class CorsConfig {

    @Bean
    public CorsFilter corsFilter() {
        CorsConfiguration config = new CorsConfiguration();
        config.addAllowedOriginPattern("*");   // 允许所有来源
        config.addAllowedHeader("*");           // 允许所有 header（包括 Authorization）
        config.addAllowedMethod("*");           // 允许所有方法
        config.setAllowCredentials(true);       // 允许携带凭证
        config.setMaxAge(3600L);               // 预检请求缓存 1 小时

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return new CorsFilter(source);
    }
}
