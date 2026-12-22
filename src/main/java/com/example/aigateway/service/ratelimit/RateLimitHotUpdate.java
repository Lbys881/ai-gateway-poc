package com.example.aigateway.service.ratelimit;

/**
 * 限流热更新管理 - 运行中动态改 QPS/桶容量
 *
 * 面试话术:
 * "线上临时紧急：某 API Key 被恶意刷到 100 QPS，
 *  从管理后台 POST /v1/admin/ratelimit/{key} 把 QPS 从 10 调到 5，
 *  立即生效不用重启。底层重建 Bucket4j 的 Bucket 实例——
 *  旧桶的令牌废弃，新桶按新规则开始计数。"
 */
public class RateLimitHotUpdate {
    // 这个类集成到现有 RateLimiter 里
    // 面试说清楚：支持运行时改 QPS / burst-capacity
}
