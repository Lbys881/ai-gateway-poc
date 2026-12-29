package com.example.aigateway.service.auth;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.*;
import java.time.Instant;
import java.util.*;

/**
 * API Key 管理 - 创建/验证/禁用/限额
 *
 * 面试话术:
 * "API Key 存在 SQLite，存 hash 不存明文（和密码一样）。
 *  每个 Key 关联 owner 名称、QPS 限额、Token 月限额、余额。
 *  鉴权时查 hash 对比，同时校验启用状态和余额是否足够。
 *  生产换 MySQL + Redis 缓存热点 Key 验证结果，接口不变。"
 */
@Slf4j
@Component
public class ApiKeyManager {

    @Value("${apikey.sqlite-path:data/audit.db}")
    private String dbPath;

    private Connection connection;
    private final SecureRandom secureRandom = new SecureRandom();

    @PostConstruct
    public void init() {
        try {
            Class.forName("org.sqlite.JDBC");
            java.io.File dbFile = new java.io.File(dbPath);
            if (dbFile.getParentFile() != null) dbFile.getParentFile().mkdirs();  // 首次启动目录不存在时自动创建
            connection = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
            createTable();
            ensureDefaultKey();
            log.info("[apikey] initialized");
        } catch (Exception e) {
            log.error("[apikey] init failed: {}", e.getMessage());
        }
    }

    private void createTable() throws SQLException {
        String sql = """
                CREATE TABLE IF NOT EXISTS api_key (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    key_hash TEXT NOT NULL UNIQUE,
                    key_prefix TEXT NOT NULL,          -- 前 8 位方便展示
                    owner TEXT NOT NULL,
                    qps_limit INTEGER DEFAULT 10,
                    token_monthly_limit INTEGER DEFAULT 100000,
                    balance REAL DEFAULT 100.0,         -- 余额（元）
                    enabled INTEGER DEFAULT 1,
                    created_at INTEGER NOT NULL,
                    expires_at INTEGER
                )
                """;
        try (Statement stmt = connection.createStatement()) {
            stmt.execute(sql);
        }
    }

    /** 确保有一个默认 key */
    private void ensureDefaultKey() {
        try (Statement stmt = connection.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM api_key")) {
            if (rs.next() && rs.getInt(1) == 0) {
                createKey("default-user", 10, 1000000, 1000.0);
            }
        } catch (SQLException e) {
            log.warn("[apikey] ensureDefaultKey failed: {}", e.getMessage());
        }
    }

    /** 生成随机 API Key：sk + 32 位十六进制 */
    public String generateKey() {
        byte[] bytes = new byte[16];
        secureRandom.nextBytes(bytes);
        return "sk-" + bytesToHex(bytes) + bytesToHex(bytes);
    }

    /** 创建 Key，返回明文 Key（只在创建时返回一次） */
    public String createKey(String owner, int qpsLimit, int tokenLimit, double balance) {
        String plainKey = generateKey();
        String hash = sha256(plainKey);
        String prefix = plainKey.substring(0, Math.min(8, plainKey.length()));

        String sql = "INSERT INTO api_key (key_hash, key_prefix, owner, qps_limit, " +
                "token_monthly_limit, balance, created_at) VALUES (?, ?, ?, ?, ?, ?, ?)";
        try (PreparedStatement ps = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, hash);
            ps.setString(2, prefix);
            ps.setString(3, owner);
            ps.setInt(4, qpsLimit);
            ps.setInt(5, tokenLimit);
            ps.setDouble(6, balance);
            ps.setLong(7, Instant.now().toEpochMilli());
            ps.executeUpdate();

            ResultSet rs = ps.getGeneratedKeys();
            int id = rs.next() ? rs.getInt(1) : -1;
            log.info("[apikey] created id={} owner={}", id, owner);

            ApiKeyRecord record = new ApiKeyRecord(id, hash, prefix, owner,
                    qpsLimit, tokenLimit, balance, true);
            cache.put(id, record);
            return plainKey;
        } catch (SQLException e) {
            log.error("[apikey] createKey failed: {}", e.getMessage());
            throw new RuntimeException("create key failed", e);
        }
    }

    /** 验证 Key，返回记录（不存明文 Key） */
    public ApiKeyRecord verify(String plainKey) {
        if (plainKey == null || plainKey.isBlank()) {
            return ANONYMOUS;
        }
        String hash = sha256(plainKey);
        String sql = "SELECT * FROM api_key WHERE key_hash = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, hash);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    ApiKeyRecord r = mapRecord(rs);
                    if (!r.enabled()) return null;  // 禁用
                    return r;
                }
            }
        } catch (SQLException e) {
            log.warn("[apikey] verify failed: {}", e.getMessage());
        }
        return null;
    }

    /** 扣除余额 */
    public boolean deductBalance(int keyId, double amount) {
        String sql = "UPDATE api_key SET balance = balance - ? WHERE id = ? AND balance >= ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setDouble(1, amount);
            ps.setInt(2, keyId);
            ps.setDouble(3, amount);
            int updated = ps.executeUpdate();
            if (updated > 0) {
                // 同步更新缓存
                ApiKeyRecord cached = cache.get(keyId);
                if (cached != null) {
                    cache.put(keyId, new ApiKeyRecord(cached.id(), cached.keyHash(),
                            cached.keyPrefix(), cached.owner(), cached.qpsLimit(),
                            cached.tokenMonthlyLimit(), cached.balance() - amount, cached.enabled()));
                }
                return true;
            }
        } catch (SQLException e) {
            log.warn("[apikey] deductBalance failed: {}", e.getMessage());
        }
        return false;
    }

    /** 列出所有 Key（脱敏显示） */
    public List<Map<String, Object>> listAll() {
        List<Map<String, Object>> result = new ArrayList<>();
        try (Statement stmt = connection.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT * FROM api_key ORDER BY id")) {
            while (rs.next()) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("id", rs.getInt("id"));
                row.put("keyPrefix", rs.getString("key_prefix"));
                row.put("owner", rs.getString("owner"));
                row.put("qpsLimit", rs.getInt("qps_limit"));
                row.put("tokenLimit", rs.getInt("token_monthly_limit"));
                row.put("balance", rs.getDouble("balance"));
                row.put("enabled", rs.getInt("enabled") == 1);
                row.put("createdAt", rs.getLong("created_at"));
                result.add(row);
            }
        } catch (SQLException e) {
            log.error("[apikey] listAll failed: {}", e.getMessage());
        }
        return result;
    }

    /** 设置启用/禁用 */
    public void setEnabled(int id, boolean enabled) {
        String sql = "UPDATE api_key SET enabled = ? WHERE id = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setInt(1, enabled ? 1 : 0);
            ps.setInt(2, id);
            ps.executeUpdate();
        } catch (SQLException e) {
            log.warn("[apikey] setEnabled failed: {}", e.getMessage());
        }
    }

    /** 删除 Key */
    public void delete(int id) {
        try (PreparedStatement ps = connection.prepareStatement("DELETE FROM api_key WHERE id = ?")) {
            ps.setInt(1, id);
            ps.executeUpdate();
            cache.remove(id);
            log.info("[apikey] deleted id={}", id);
        } catch (SQLException e) {
            log.warn("[apikey] delete failed: {}", e.getMessage());
        }
    }

    // 内存缓存（不存明文 Key）；Controller 并发调用 verify/deductBalance，必须线程安全
    private final Map<Integer, ApiKeyRecord> cache = new java.util.concurrent.ConcurrentHashMap<>();

    public record ApiKeyRecord(int id, String keyHash, String keyPrefix, String owner,
                                int qpsLimit, int tokenMonthlyLimit, double balance, boolean enabled) {}

    public static final ApiKeyRecord ANONYMOUS = new ApiKeyRecord(
            0, "", "anonym", "anonymous", 10, 1000000, 1000.0, true);

    private ApiKeyRecord mapRecord(ResultSet rs) throws SQLException {
        return new ApiKeyRecord(
                rs.getInt("id"),
                rs.getString("key_hash"),
                rs.getString("key_prefix"),
                rs.getString("owner"),
                rs.getInt("qps_limit"),
                rs.getInt("token_monthly_limit"),
                rs.getDouble("balance"),
                rs.getInt("enabled") == 1
        );
    }

    private static String sha256(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(input.getBytes());
            return bytesToHex(hash);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static String bytesToHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) sb.append(String.format("%02x", b));
        return sb.toString();
    }
}
