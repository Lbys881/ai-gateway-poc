package com.example.aigateway.service.routing;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 灰度/A-B 路由 - 按用户/请求头/权重切流到不同 Provider
 *
 * 面试话术:
 * "大厂 AI 平台做模型升级的标准操作——不能直接全量切，会炸的。
 *  我的实现支持三种灰度策略：
 *  1. **权重灰度**：主力 80% → 新模型 20%，运行一天看指标
 *  2. **用户白名单**：把自己/测试同事加到白名单，只让我们走新模型
 *  3. **请求头灰度**：带 X-Gray-Version: v2 就切到新 Provider
 *  生产接 Nacos 动态改灰度规则，不用重启。"
 */
@Slf4j
@Component
public class GrayReleaseRouter {

    /** 灰度规则 */
    private final Map<String, GrayRule> rules = new ConcurrentHashMap<>();

    /** 用户白名单：userId → 强制 Provider */
    private final Map<String, String> userOverride = new ConcurrentHashMap<>();

    public GrayReleaseRouter() {
        // 默认规则：deepseek 主力，新 Provider 试 10%
        addRule("deepseek-chat-v2", new GrayRule(
                "deepseek-chat",      // 主 Provider
                "deepseek-reasoner",  // 灰度 Provider
                10,                   // 灰度流量 %
                GrayStrategy.WEIGHT
        ));
    }

    /** 根据灰度规则选 Provider */
    public String pickWithGray(String model, String userId, Map<String, String> headers) {
        // 1. 用户白名单优先
        if (userId != null && userOverride.containsKey(userId)) {
            String provider = userOverride.get(userId);
            log.debug("[gray] user override: userId={} → provider={}", userId, provider);
            return provider;
        }

        // 2. 请求头灰度
        if (headers != null && headers.containsKey("X-Gray-Version")) {
            String version = headers.get("X-Gray-Version");
            GrayRule rule = rules.get(model + "-v" + version);
            if (rule != null) {
                log.debug("[gray] header match: X-Gray-Version={}", version);
                return rule.grayProvider;
            }
        }

        // 3. 权重灰度
        GrayRule rule = rules.get(model);
        if (rule != null && rule.strategy == GrayStrategy.WEIGHT) {
            if (Math.random() * 100 < rule.grayPercent) {
                log.debug("[gray] weighted gray hit: {}% → {}", rule.grayPercent, rule.grayProvider);
                return rule.grayProvider;
            }
            return rule.mainProvider;
        }

        return null; // 不参与灰度，让正常 Router 处理
    }

    /** 添加灰度规则 */
    public void addRule(String model, GrayRule rule) {
        rules.put(model, rule);
        log.info("[gray] rule added: model={} → {}({}%) / {}", model,
                rule.mainProvider, 100 - rule.grayPercent, rule.grayProvider);
    }

    /** 设置用户白名单 */
    public void setUserOverride(String userId, String provider) {
        userOverride.put(userId, provider);
    }

    /** 移除规则 */
    public void removeRule(String model) {
        rules.remove(model);
    }

    /** 查看当前规则 */
    public Map<String, Object> getRules() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("rules", rules.values());
        result.put("userOverrides", userOverride);
        return result;
    }

    public record GrayRule(String mainProvider, String grayProvider, int grayPercent, GrayStrategy strategy) {}
    public enum GrayStrategy { WEIGHT, HEADER, USER }
}
