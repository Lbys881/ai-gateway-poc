package com.example.aigateway.controller;

import com.example.aigateway.service.audit.AuditLogger;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.io.File;
import java.io.FileInputStream;
import java.util.*;

/**
 * 审计数据导出 API - CSV / JSON / SQLite DB 下载
 */
@Slf4j
@RestController
@RequestMapping("/v1/admin/export")
public class ExportController {

    private final AuditLogger auditLogger;

    @Value("${audit.sqlite-path:data/audit.db}")
    private String dbPath;

    public ExportController(AuditLogger auditLogger) {
        this.auditLogger = auditLogger;
    }

    /** JSON 导出 - 指定时间范围按维度分组 */
    @GetMapping("/json")
    public ResponseEntity<?> exportJson(
            @RequestParam(defaultValue = "86400000") long timeWindowMs,
            @RequestParam(defaultValue = "provider") String groupBy) {

        long now = System.currentTimeMillis();
        long fromTs = now - timeWindowMs;

        List<Map<String, Object>> data = auditLogger.queryStats(groupBy, fromTs, now);
        return ResponseEntity.ok(Map.of(
                "exportTime", now,
                "from", fromTs,
                "to", now,
                "groupBy", groupBy,
                "data", data
        ));
    }

    /** CSV 导出 */
    @GetMapping("/csv")
    public ResponseEntity<byte[]> exportCsv(
            @RequestParam(defaultValue = "86400000") long timeWindowMs) {

        StringBuilder csv = new StringBuilder();
        csv.append("dimension,call_count,total_tokens,avg_cost_ms,success_count,fail_count\n");

        long now = System.currentTimeMillis();
        long fromTs = now - timeWindowMs;
        List<Map<String, Object>> stats = auditLogger.queryStats("provider", fromTs, now);
        for (Map<String, Object> row : stats) {
            csv.append(String.format("%s,%d,%d,%d,%d,%d\n",
                    row.getOrDefault("dimension", ""),
                    row.getOrDefault("callCount", 0),
                    row.getOrDefault("totalTokens", 0),
                    row.getOrDefault("avgCostMs", 0),
                    row.getOrDefault("successCount", 0),
                    row.getOrDefault("failCount", 0)));
        }

        byte[] bytes = csv.toString().getBytes();
        return ResponseEntity.ok()
                .header("Content-Disposition", "attachment; filename=call_log_" + now + ".csv")
                .contentType(MediaType.parseMediaType("text/csv"))
                .body(bytes);
    }

    /** 数据库文件下载（直接拷走 SQLite） */
    @GetMapping("/db")
    public ResponseEntity<byte[]> exportDb() {
        try {
            File dbFile = new File(dbPath);
            if (!dbFile.exists()) {
                return ResponseEntity.notFound().build();
            }
            byte[] content = new byte[(int) dbFile.length()];
            try (FileInputStream fis = new FileInputStream(dbFile)) {
                fis.read(content);
            }
            return ResponseEntity.ok()
                    .header("Content-Disposition", "attachment; filename=audit_" + System.currentTimeMillis() + ".db")
                    .contentType(MediaType.APPLICATION_OCTET_STREAM)
                    .body(content);
        } catch (Exception e) {
            log.error("[export/db] failed: {}", e.getMessage());
            return ResponseEntity.internalServerError().build();
        }
    }
}
