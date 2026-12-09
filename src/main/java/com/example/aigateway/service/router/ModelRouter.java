package com.example.aigateway.service.router;

import com.example.aigateway.config.ProviderProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Random;

/**
 * 模型路由 - 按 model 名称 + 权重选择 provider
 *
 * 面试话术:
 * "路由器分两步——先按 model 名过滤出支持这个模型的 provider 列表，
 *  再按 weight 做加权随机。这样可以实现'主力通道占 80% 流量，备用占 20%'。
 *  后续如果要加熔断/健康检查，就在这里加一层——不健康的 provider weight 置 0。"
 */
@Slf4j
@Component
public class ModelRouter {

    private final ProviderProperties properties;
    private final Random random = new Random();

    public ModelRouter(ProviderProperties properties) {
        this.properties = properties;
    }

    /**
     * 根据模型名选择 provider
     * @throws IllegalArgumentException 如果没有 provider 支持这个模型
     */
    public ProviderProperties.Provider pick(String model) {
        List<ProviderProperties.Provider> candidates = properties.getProviders().stream()
                .filter(p -> p.isEnabled())
                .filter(p -> p.getModels().contains(model))
                .toList();

        if (candidates.isEmpty()) {
            log.error("[router] no provider supports model={}", model);
            throw new IllegalArgumentException("No provider supports model: " + model);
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
