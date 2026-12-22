package com.example.aigateway.service.audit;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.sql.*;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * SQLite 审计日志 - 记录每次 API 调用的 Token 消耗、耗时、Provider
 *
 * 面试话术:
 * "用 JDBC 直连 SQLite，单机零配置——db 文件放 data/audit.db，自动建表。
 *  记录维度：apiKey、model、provider、promptTokens、completionTokens、cost(ms)、success。
 *  看板接口直接 SQL count + group by 就能出报表。
 *  生产换 MySQL/Postgres + MyBatis，接口不用变。"
 */
@Slf4j
@Component
public class AuditLogger {

    @Value("${audit.sqlite-path:data/audit.db}")
    private String dbPath;

    private Connection connection;

    @PostConstruct
    public void init() {
        try {
            Class.forName("org.sqlite.JDBC");
            connection = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
            createTable();
            log.info("[audit] SQLite initialized: {}", dbPath);
        } catch (Exception e) {
            log.error("[audit] SQLite init failed: {}", e.getMessage());
        }
    }

    private void createTable() throws SQLException {
        String sql = """
                CREATE TABLE IF NOT EXISTS call_log (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    timestamp INTEGER NOT NULL,
                    api_key TEXT NOT NULL,
                    model TEXT NOT NULL,
                    provider TEXT NOT NULL,
                    endpoint TEXT NOT NULL,
                    prompt_tokens INTEGER DEFAULT 0,
                    completion_tokens INTEGER DEFAULT 0,
                    cost_ms INTEGER DEFAULT 0,
                    success INTEGER DEFAULT 1,
                    error_msg TEXT
                )
                """;
        try (Statement stmt = connection.createStatement()) {
            stmt.execute(sql);
        }

        String idx1 = "CREATE INDEX IF NOT EXISTS idx_api_key ON call_log(api_key)";
        String idx2 = "CREATE INDEX IF NOT EXISTS idx_timestamp ON call_log(timestamp)";
        String idx3 = "CREATE INDEX IF NOT EXISTS idx_model ON call_log(model)";
        try (Statement stmt = connection.createStatement()) {
            stmt.execute(idx1);
            stmt.execute(idx2);
            stmt.execute(idx3);
        }
    }

    /**
     * 记录一次调用
     */
    public void logCall(String apiKey, String model, String provider, String endpoint,
                        int promptTokens, int completionTokens, long costMs,
                        boolean success, String errorMsg) {
        if (connection == null) return;

        String sql = "INSERT INTO call_log (timestamp, api_key, model, provider, endpoint, " +
                "prompt_tokens, completion_tokens, cost_ms, success, error_msg) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setLong(1, Instant.now().toEpochMilli());
            ps.setString(2, apiKey);
            ps.setString(3, model);
            ps.setString(4, provider);
            ps.setString(5, endpoint);
            ps.setInt(6, promptTokens);
            ps.setInt(7, completionTokens);
            ps.setLong(8, costMs);
            ps.setInt(9, success ? 1 : 0);
            ps.setString(10, errorMsg);
            ps.executeUpdate();
        } catch (SQLException e) {
            log.warn("[audit] logCall failed: {}", e.getMessage());
        }
    }

    /**
     * 聚合统计 - 按维度分组
     */
    public List<Map<String, Object>> queryStats(String groupBy, long fromTs, long toTs) {
        if (connection == null) return List.of();

        // 安全限制：只允许这几个维度
        List<String> allowed = List.of("model", "provider", "api_key", "endpoint");
        if (!allowed.contains(groupBy)) {
            throw new IllegalArgumentException("groupBy must be one of: " + allowed);
        }

        String sql = String.format("""
                SELECT %s as dim, 
                       COUNT(*) as call_count,
                       SUM(prompt_tokens + completion_tokens) as total_tokens,
                       AVG(cost_ms) as avg_cost_ms,
                       SUM(CASE WHEN success = 1 THEN 1 ELSE 0 END) as success_count,
                       SUM(CASE WHEN success = 0 THEN 1 ELSE 0 END) as fail_count
                FROM call_log
                WHERE timestamp >= ? AND timestamp <= ?
                GROUP BY %s
                ORDER BY call_count DESC
                """, groupBy, groupBy);

        List<Map<String, Object>> results = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setLong(1, fromTs);
            ps.setLong(2, toTs);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> row = new HashMap<>();
                    row.put("dimension", rs.getString("dim"));
                    row.put("callCount", rs.getLong("call_count"));
                    row.put("totalTokens", rs.getLong("total_tokens"));
                    row.put("avgCostMs", Math.round(rs.getDouble("avg_cost_ms")));
                    row.put("successCount", rs.getLong("success_count"));
                    row.put("failCount", rs.getLong("fail_count"));
                    results.add(row);
                }
            }
        } catch (SQLException e) {
            log.error("[audit] queryStats failed: {}", e.getMessage());
        }
        return results;
    }

    /** 总调用数 */
    public long totalCalls() {
        if (connection == null) return 0;
        try (Statement stmt = connection.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM call_log")) {
            return rs.next() ? rs.getLong(1) : 0;
        } catch (SQLException e) {
            return 0;
        }
    }

    /** 清理 cutoff 之前的记录，返回删除行数 */
    public int deleteBefore(String cutoffDate) {
        if (connection == null) return 0;
        // cutoffDate 是 ISO date，转 epoch ms（当天 00:00）
        long cutoffMs = java.time.LocalDate.parse(cutoffDate)
                .atStartOfDay(java.time.ZoneOffset.UTC)
                .toInstant().toEpochMilli();
        try (PreparedStatement ps = connection.prepareStatement(
                "DELETE FROM call_log WHERE timestamp < ?")) {
            ps.setLong(1, cutoffMs);
            return ps.executeUpdate();
        } catch (Exception e) {
            log.warn("[audit] deleteBefore failed: {}", e.getMessage());
            return 0;
        }
    }

    /** 总 Token 消耗 */
    public long totalTokens() {
        if (connection == null) return 0;
        try (Statement stmt = connection.createStatement();
             ResultSet rs = stmt.executeQuery(
                     "SELECT COALESCE(SUM(prompt_tokens + completion_tokens), 0) FROM call_log")) {
            return rs.next() ? rs.getLong(1) : 0;
        } catch (SQLException e) {
            return 0;
        }
    }
}
