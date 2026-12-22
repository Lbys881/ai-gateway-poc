package com.example.aigateway.service.conversation;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.sql.*;
import java.time.Instant;
import java.util.*;

/**
 * 会话记忆 - SQLite 存多轮对话历史
 *
 * 面试话术:
 * "用 SQLite 存会话，key 是 conversationId + apiKey，每条消息存 role/content/timestamp。
 *  支持按会话查历史、截取最近 N 条喂给模型做上下文。
 *  生产换 Redis（TTL 自动过期）或 Postgres JSONB 存更长历史。"
 */
@Slf4j
@Component
public class ConversationStore {

    @Value("${conversation.sqlite-path:data/audit.db}")
    private String dbPath;

    private Connection connection;

    @PostConstruct
    public void init() {
        try {
            Class.forName("org.sqlite.JDBC");
            connection = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
            createTable();
            log.info("[conversation] initialized");
        } catch (Exception e) {
            log.error("[conversation] init failed: {}", e.getMessage());
        }
    }

    private void createTable() throws SQLException {
        String convSql = """
                CREATE TABLE IF NOT EXISTS conversation (
                    id TEXT PRIMARY KEY,
                    api_key TEXT NOT NULL,
                    title TEXT DEFAULT '',
                    model TEXT NOT NULL,
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL
                )
                """;
        String msgSql = """
                CREATE TABLE IF NOT EXISTS conversation_message (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    conversation_id TEXT NOT NULL,
                    role TEXT NOT NULL,
                    content TEXT NOT NULL,
                    timestamp INTEGER NOT NULL,
                    FOREIGN KEY (conversation_id) REFERENCES conversation(id)
                )
                """;
        try (Statement stmt = connection.createStatement()) {
            stmt.execute(convSql);
            stmt.execute(msgSql);

            // 索引
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_conv_api_key ON conversation(api_key)");
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_msg_conv_id ON conversation_message(conversation_id)");
        }
    }

    /** 创建新会话 */
    public String createConversation(String apiKey, String model, String title) {
        String id = UUID.randomUUID().toString();
        long now = Instant.now().toEpochMilli();
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO conversation (id, api_key, title, model, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, id);
            ps.setString(2, apiKey);
            ps.setString(3, title != null ? title : "New Conversation");
            ps.setString(4, model);
            ps.setLong(5, now);
            ps.setLong(6, now);
            ps.executeUpdate();
            log.info("[conversation] created id={} model={}", id, model);
            return id;
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /** 追加消息 */
    public void addMessage(String conversationId, String role, String content) {
        long now = Instant.now().toEpochMilli();
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO conversation_message (conversation_id, role, content, timestamp) VALUES (?, ?, ?, ?)")) {
            ps.setString(1, conversationId);
            ps.setString(2, role);
            ps.setString(3, content);
            ps.setLong(4, now);
            ps.executeUpdate();

            // 更新 conversation.updated_at
            try (PreparedStatement ps2 = connection.prepareStatement(
                    "UPDATE conversation SET updated_at = ? WHERE id = ?")) {
                ps2.setLong(1, now);
                ps2.setString(2, conversationId);
                ps2.executeUpdate();
            }
        } catch (SQLException e) {
            log.warn("[conversation] addMessage failed: {}", e.getMessage());
        }
    }

    /** 查会话列表（按 apiKey） */
    public List<Map<String, Object>> listConversations(String apiKey) {
        List<Map<String, Object>> result = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT * FROM conversation WHERE api_key = ? ORDER BY updated_at DESC")) {
            ps.setString(1, apiKey);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", rs.getString("id"));
                    row.put("title", rs.getString("title"));
                    row.put("model", rs.getString("model"));
                    row.put("createdAt", rs.getLong("created_at"));
                    row.put("updatedAt", rs.getLong("updated_at"));
                    result.add(row);
                }
            }
        } catch (SQLException e) {
            log.warn("[conversation] list failed: {}", e.getMessage());
        }
        return result;
    }

    /** 查会话历史消息 */
    public List<Map<String, Object>> getMessages(String conversationId, int limit) {
        List<Map<String, Object>> result = new ArrayList<>();
        String sql = limit > 0
                ? "SELECT * FROM conversation_message WHERE conversation_id = ? ORDER BY timestamp DESC LIMIT ?"
                : "SELECT * FROM conversation_message WHERE conversation_id = ? ORDER BY timestamp DESC";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, conversationId);
            if (limit > 0) ps.setInt(2, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("role", rs.getString("role"));
                    row.put("content", rs.getString("content"));
                    row.put("timestamp", rs.getLong("timestamp"));
                    result.add(row);
                }
            }
        } catch (SQLException e) {
            log.warn("[conversation] getMessages failed: {}", e.getMessage());
        }
        // 反向，按时间正序
        Collections.reverse(result);
        return result;
    }

    /** 删除会话 */
    public void deleteConversation(String conversationId) {
        try (PreparedStatement ps1 = connection.prepareStatement(
                "DELETE FROM conversation_message WHERE conversation_id = ?");
             PreparedStatement ps2 = connection.prepareStatement(
                     "DELETE FROM conversation WHERE id = ?")) {
            ps1.setString(1, conversationId);
            ps1.executeUpdate();
            ps2.setString(1, conversationId);
            ps2.executeUpdate();
        } catch (SQLException e) {
            log.warn("[conversation] delete failed: {}", e.getMessage());
        }
    }
}
