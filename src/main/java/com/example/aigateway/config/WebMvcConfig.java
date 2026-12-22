package com.example.aigateway.config;

import com.example.aigateway.service.auth.AuthInterceptor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Web MVC 配置 - 注册鉴权拦截器
 */
@Configuration
public class WebMvcConfig implements WebMvcConfigurer {

    private final AuthInterceptor authInterceptor;

    @Value("${auth.enabled:false}")
    private boolean authEnabled;

    public WebMvcConfig(AuthInterceptor authInterceptor) {
        this.authInterceptor = authInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        if (authEnabled) {
            registry.addInterceptor(authInterceptor)
                    .addPathPatterns("/v1/**")
                    .excludePathPatterns(
                            "/v1/admin/apikeys",       // 建 Key 时不需要鉴权（首次引导）
                            "/v1/actuator/**",         // Actuator
                            "/error",
                            "/static/**"
                    );
        }
    }
}
