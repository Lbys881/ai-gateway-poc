package com.example.aigateway.service.pricing;

import com.example.aigateway.service.auth.ApiKeyManager;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Token 计费 - 按模型单价扣费
 *
 * 面试话术:
 * "每个模型配一个单价（元/千 token），从配置或数据库加载。
 *  扣费公式：(promptTokens + completionTokens) / 1000 * pricePer1k。
 *  调用时先算好费用，扣完再放行（或放行后异步扣）。余额不足返回 402 Payment Required。"
 */
@Slf4j
@Component
public class PricingEngine {

    private final ApiKeyManager apiKeyManager;

    /** 模型单价表（元 / 1000 token） */
    private final Map<String, Double> pricingTable = new ConcurrentHashMap<>();

    public PricingEngine(ApiKeyManager apiKeyManager) {
        this.apiKeyManager = apiKeyManager;
        loadDefaultPricing();
    }

    private void loadDefaultPricing() {
        // 参考 2024 年底各厂商公开价格
        pricingTable.put("deepseek-chat", 0.14);      // 0.14 元/千 token
        pricingTable.put("deepseek-reasoner", 0.55);
        pricingTable.put("gpt-4o-mini", 0.15);
        pricingTable.put("gpt-4o", 2.50);
        pricingTable.put("qwen-plus", 0.80);
        pricingTable.put("qwen-max", 2.50);
        pricingTable.put("text-embedding-v2", 0.07);
        pricingTable.put("text-embedding-3-small", 0.02);
        log.info("[pricing] loaded {} model prices", pricingTable.size());
    }

    /** 估算本次调用费用 */
    public double estimateCost(String model, int promptTokens, int completionTokens) {
        double pricePer1k = pricingTable.getOrDefault(model, 0.50);  // 默认 0.5 元/千
        int totalTokens = promptTokens + completionTokens;
        return (totalTokens / 1000.0) * pricePer1k;
    }

    /** 执行扣费（apiKeyId<=0 表示匿名调用，不扣费） */
    public boolean charge(int apiKeyId, String model, int promptTokens, int completionTokens) {
        if (apiKeyId <= 0) return true;
        double cost = estimateCost(model, promptTokens, completionTokens);
        if (cost <= 0) return true;

        boolean ok = apiKeyManager.deductBalance(apiKeyId, cost);
        if (ok) {
            log.info("[pricing] charged keyId={} model={} tokens={} cost={}yuan",
                    apiKeyId, model, promptTokens + completionTokens,
                    Math.round(cost * 10000) / 10000.0);
        } else {
            log.warn("[pricing] charge FAILED keyId={} balance insufficient cost={}", apiKeyId, cost);
        }
        return ok;
    }

    /** 设置或更新模型价格 */
    public void setPrice(String model, double pricePer1k) {
        pricingTable.put(model, pricePer1k);
        log.info("[pricing] set model={} price={}yuan/1k", model, pricePer1k);
    }

    /** 获取价格表 */
    public Map<String, Double> getPricingTable() {
        return new java.util.TreeMap<>(pricingTable);
    }

    /** 查某个模型价格 */
    public double getPrice(String model) {
        return pricingTable.getOrDefault(model, 0.50);
    }
}
