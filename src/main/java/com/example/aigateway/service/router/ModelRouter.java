package com.example.aigateway.service.router;

import com.example.aigateway.config.ProviderProperties;
import com.example.aigateway.service.circuitbreaker.ProviderCircuitBreaker;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Random;

/**
 * 模型路由 - 按 model 名称 + 权重选择 provider + 熔断摘除
 *
 * 面试话术:
 * "路由分三步——先按 model 过滤，再按熔断状态过滤掉 OPEN 的 Provider，
 *  最后按 weight 加权随机。某个 Provider 连续失败 50% 就自动摘除，
 *  30 秒后半开试 5 个请求，成功就恢复。"
 */
@Slf4j
@Component
public class ModelRouter {

    private final ProviderProperties properties;
    private final ProviderCircuitBreaker circuitBreaker;
    private final Random random = new Random();

    public ModelRouter(ProviderProperties properties, ProviderCircuitBreaker circuitBreaker) {
        this.properties = properties;
        this.circuitBreaker = circuitBreaker;
    }

    /**
     * 根据模型名选择 provider（自动跳过熔断 OPEN 的）
     * @throws IllegalArgumentException 如果没有 provider 支持这个模型（或都被熔断了）
     */
    public ProviderProperties.Provider pick(String model) {
        List<ProviderProperties.Provider> candidates = properties.getProviders().stream()
                .filter(p -> p.isEnabled())
                .filter(p -> p.getModels().contains(model))
                .filter(p -> circuitBreaker.isAvailable(p.getName()))  // 跳过熔断的
                .toList();

        if (candidates.isEmpty()) {
            // 诊断一下：是没 Provider 支持，还是全熔断了
            long total = properties.getProviders().stream()
                    .filter(p -> p.isEnabled() && p.getModels().contains(model)).count();
            if (total == 0) {
                log.error("[router] no provider supports model={}", model);
                throw new IllegalArgumentException("No provider supports model: " + model);
            } else {
                log.error("[router] all providers for model={} are CIRCUIT_OPEN", model);
                throw new IllegalStateException("All providers for model " + model + " are unavailable");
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
