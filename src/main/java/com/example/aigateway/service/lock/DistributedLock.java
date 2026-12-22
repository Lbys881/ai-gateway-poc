package com.example.aigateway.service.lock;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.sql.*;
import java.time.Instant;
import java.util.concurrent.TimeUnit;

/**
 * 分布式锁 - SQLite 实现（乐观锁 + 自旋）
 *
 * 面试话术:
 * "Token 计费扣余额不能并发乱扣——两个请求同时查到余额 100 都扣 50，最后变成 50 而不是 0。
 *  用数据库乐观锁最简单：UPDATE api_key SET balance = balance - 50 WHERE id = ? AND balance >= 50.
 *  返回影响行数 >0 才说明扣成功，否则说明被别人抢先了。
 *  生产接 Redis SETNX 做分布式锁更轻，SQLite 单机够用。"
 */
@Slf4j
@Component
public class DistributedLock {

    private Connection connection;

    @Value("${distributed-lock.sqlite-path:data/audit.db}")
    private String dbPath;

    public static final long DEFAULT_LOCK_TIMEOUT_MS = 10_000;
    public static final long DEFAULT_RETRY_INTERVAL_MS = 50;

    @PostConstruct
    public void init() {
        try {
            Class.forName("org.sqlite.JDBC");
            connection = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
            // 加锁表
            try (Statement stmt = connection.createStatement()) {
                stmt.execute("""
                        CREATE TABLE IF NOT EXISTS distributed_lock (
                            lock_key TEXT PRIMARY KEY,
                            owner_id TEXT NOT NULL,
                            expire_at INTEGER NOT NULL
                        )
                        """);
            }
            log.info("[lock] initialized");
        } catch (Exception e) {
            log.error("[lock] init failed: {}", e.getMessage());
        }
    }

    /** 尝试获取锁（非阻塞） */
    public boolean tryLock(String lockKey, String ownerId, long timeoutMs) {
        long now = Instant.now().toEpochMilli();
        long expireAt = now + timeoutMs;

        String sql = "INSERT OR IGNORE INTO distributed_lock (lock_key, owner_id, expire_at) " +
                "VALUES (?, ?, ?)";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, lockKey);
            ps.setString(2, ownerId);
            ps.setLong(3, expireAt);
            int inserted = ps.executeUpdate();
            if (inserted > 0) {
                return true;  // 拿到锁
            }

            // 没拿到，检查是否过期，过期了抢占
            String checkExpired = "SELECT owner_id, expire_at FROM distributed_lock WHERE lock_key = ?";
            try (PreparedStatement ps2 = connection.prepareStatement(checkExpired)) {
                ps2.setString(1, lockKey);
                try (ResultSet rs = ps2.executeQuery()) {
                    if (rs.next()) {
                        long existingExpire = rs.getLong("expire_at");
                        if (existingExpire < now) {
                            // 过期了，更新为我的
                            String updateLock = "UPDATE distributed_lock SET owner_id = ?, expire_at = ? " +
                                    "WHERE lock_key = ? AND expire_at = ?";
                            try (PreparedStatement ps3 = connection.prepareStatement(updateLock)) {
                                ps3.setString(1, ownerId);
                                ps3.setLong(2, expireAt);
                                ps3.setString(3, lockKey);
                                ps3.setLong(4, existingExpire);
                                return ps3.executeUpdate() > 0;
                            }
                        }
                    }
                }
            }
        } catch (SQLException e) {
            log.warn("[lock] tryLock failed: {}", e.getMessage());
        }
        return false;
    }

    /** 阻塞获取锁（带重试） */
    public boolean lock(String lockKey, String ownerId, long waitMs, long lockTimeoutMs) {
        long deadline = System.currentTimeMillis() + waitMs;
        while (System.currentTimeMillis() < deadline) {
            if (tryLock(lockKey, ownerId, lockTimeoutMs)) {
                return true;
            }
            try {
                TimeUnit.MILLISECONDS.sleep(DEFAULT_RETRY_INTERVAL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    /** 释放锁 */
    public void unlock(String lockKey, String ownerId) {
        String sql = "DELETE FROM distributed_lock WHERE lock_key = ? AND owner_id = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, lockKey);
            ps.setString(2, ownerId);
            ps.executeUpdate();
        } catch (SQLException e) {
            log.warn("[lock] unlock failed: {}", e.getMessage());
        }
    }

    /** 状态 */
    public java.util.Map<String, Object> status() {
        java.util.Map<String, Object> result = new java.util.LinkedHashMap<>();
        long active = 0;
        try (Statement stmt = connection.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM distributed_lock WHERE expire_at > " + Instant.now().toEpochMilli())) {
            if (rs.next()) active = rs.getLong(1);
        } catch (Exception ignored) {}
        result.put("activeLocks", active);
        return result;
    }
}
