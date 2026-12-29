package com.example.aigateway.service.ratelimit;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * RateLimiter 单元测试
 */
class RateLimiterTest {

    @Test
    void testHotUpdateTakesEffect() {
        RateLimiter rateLimiter = new RateLimiter();

        // 全局默认调成 1 QPS / 容量 1
        rateLimiter.setDefaultQps(1);
        rateLimiter.setDefaultBurstCapacity(1);
        assertTrue(rateLimiter.tryAcquire("key-a"));
        assertFalse(rateLimiter.tryAcquire("key-a"), "1 QPS 下第二次应立即被限流");

        // 按 Key 热更新为 5 QPS / 容量 5，立即生效（重建桶）
        rateLimiter.setQps("key-a", 5);
        rateLimiter.setBurstCapacity("key-a", 5);
        for (int i = 0; i < 5; i++) {
            assertTrue(rateLimiter.tryAcquire("key-a"), "热更新后应放行第 " + (i + 1) + " 次");
        }
        assertFalse(rateLimiter.tryAcquire("key-a"), "5 个令牌用完后应被限流");
    }

    @Test
    void testPerKeyOverrideDoesNotAffectOthers() {
        RateLimiter rateLimiter = new RateLimiter();
        rateLimiter.setDefaultQps(10);
        rateLimiter.setDefaultBurstCapacity(10);

        rateLimiter.setQps("key-a", 1);
        rateLimiter.setBurstCapacity("key-a", 1);
        assertTrue(rateLimiter.tryAcquire("key-a"));
        assertFalse(rateLimiter.tryAcquire("key-a"));

        // key-b 仍走全局默认 10 QPS，不受 key-a 覆盖影响
        for (int i = 0; i < 10; i++) {
            assertTrue(rateLimiter.tryAcquire("key-b"));
        }
        assertFalse(rateLimiter.tryAcquire("key-b"));
    }
}
