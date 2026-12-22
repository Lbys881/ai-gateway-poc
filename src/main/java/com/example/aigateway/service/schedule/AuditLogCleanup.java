package com.example.aigateway.service.schedule;

import com.example.aigateway.service.audit.AuditLogger;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

/**
 * 审计日志自动清理 - 每周清理 90 天前的记录
 *
 * 面试话术:
 * "审计日志不能无限涨——生产跑半年 SQLite 文件能到几个 G。
 *  定时任务每周一凌晨 2 点跑，删除 90 天前的记录，
 *  保留近 3 个月供合规审计。阈值可以运行时改（RuntimeConfigController 已实现）。
 *  面试就说这是 '数据生命周期管理'，大厂运维必备。"
 */
@Slf4j
@Component
@EnableScheduling
public class AuditLogCleanup {

    @Value("${audit.retention-days:90}")
    private int retentionDays;

    @Value("${audit.cleanup.cron:0 0 2 ? * MON}")
    private String cron;

    private final AuditLogger auditLogger;

    public AuditLogCleanup(AuditLogger auditLogger) {
        this.auditLogger = auditLogger;
    }

    @PostConstruct
    public void logConfig() {
        log.info("[cleanup] retention={}d, cron={}", retentionDays, cron);
    }

    /** 每周一凌晨 2 点清理 */
    @Scheduled(cron = "${audit.cleanup.cron:0 0 2 ? * MON}")
    public void cleanup() {
        try {
            LocalDate cutoff = LocalDate.now().minusDays(retentionDays);
            String cutoffStr = cutoff.format(DateTimeFormatter.ISO_LOCAL_DATE);
            int deleted = auditLogger.deleteBefore(cutoffStr);
            log.info("[cleanup] deleted {} audit logs before {}", deleted, cutoffStr);
        } catch (Exception e) {
            log.error("[cleanup] failed: {}", e.getMessage());
        }
    }
}
