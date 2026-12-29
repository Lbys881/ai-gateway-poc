package com.example.aigateway.service.router;

import com.example.aigateway.config.ProviderProperties;
import com.example.aigateway.service.circuitbreaker.ProviderCircuitBreaker;
import com.example.aigateway.service.health.ProviderHealthChecker;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Random;

/**
 * 模型路由 - 按 model 名称 + 权重选择 provider + 健康检查/熔断摘除
 *
 * 面试话术:
 * "路由分四步——先按 model 过滤，再按探活状态过滤掉 UNHEALTHY 的 Provider，
 *  再按熔断状态过滤掉 OPEN 的 Provider，最后按 weight 加权随机。
 *  探活是时间维度（不调也能发现挂了），熔断是流量维度（调用失败触发），两层独立保护。
 *  某个 Provider 滑动窗口 20 次调用失败率 50% 就自动摘除，30 秒后半开试 5 个请求，成功就恢复。"
 */
@Slf4j
@Component
public class ModelRouter {

    private final ProviderProperties properties;
    private final ProviderCircuitBreaker circuitBreaker;
    private final ProviderHealthChecker healthChecker;
    private final Random random = new Random();

    public ModelRouter(ProviderProperties properties,
                       ProviderCircuitBreaker circuitBreaker,
                       ProviderHealthChecker healthChecker) {
        this.properties = properties;
        this.circuitBreaker = circuitBreaker;
        this.healthChecker = healthChecker;
    }

    /**
     * 根据模型名选择 provider（自动跳过探活 UNHEALTHY / 熔断 OPEN 的）
     * @throws IllegalArgumentException 如果没有 provider 支持这个模型（或都被摘除了）
     */
    public ProviderProperties.Provider pick(String model) {
        List<ProviderProperties.Provider> candidates = properties.getProviders().stream()
                .filter(p -> p.isEnabled())
                .filter(p -> p.getModels().contains(model))
                .filter(p -> healthChecker.isHealthy(p.getName()))      // 跳过探活 UNHEALTHY 的
                .filter(p -> circuitBreaker.isAvailable(p.getName()))  // 跳过熔断 OPEN 的
                .toList();

        if (candidates.isEmpty()) {
            // 诊断一下：是没 Provider 支持，还是全被健康检查/熔断摘除了
            long total = properties.getProviders().stream()
                    .filter(p -> p.isEnabled() && p.getModels().contains(model)).count();
            if (total == 0) {
                log.error("[router] no provider supports model={}", model);
                throw new IllegalArgumentException("No provider supports model: " + model);
            } else {
                log.error("[router] all providers for model={} are unavailable (health UNHEALTHY or circuit OPEN)", model);
                throw new IllegalStateException("All providers for model " + model + " are unavailable (health UNHEALTHY or circuit OPEN)");
            }
        }

        // 加权随机
        int totalWeight = candidates.stream().mapToInt(ProviderProperties.Provider::getWeight).sum();
        int r = random.nextInt(totalWeight);
        int cumulative = 0;
        for (ProviderProperties.Provider p : candidates) {
            cumulative += p.getWeight();
            if (r < cumulative) {
                log.debug("[router] model={} picked provider={}", model, p.getName());
                return p;
            }
        }
        return candidates.get(candidates.size() - 1);
    }
}
