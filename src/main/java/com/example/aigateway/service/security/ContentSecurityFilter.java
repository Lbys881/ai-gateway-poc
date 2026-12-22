package com.example.aigateway.service.security;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.regex.Pattern;

/**
 * 内容安全过滤器 - 敏感词拦截 + PII 脱敏
 *
 * 面试话术:
 * "金融/企业客户的 AI 网关，内容安全是刚需——不能让模型吐出来敏感词或用户隐私。
 *  我这个实现分两层：第一层是内置敏感词字典（政治/色情/暴力/涉恐），
 *  第二层是 PII 正则脱敏（手机号/身份证/邮箱/银行卡）。
 *  敏感词可以配置成 BLOCK（直接拒绝请求）或 WARN（打日志放行）。
 *  生产接阿里云内容安全/腾讯云文本审核 API，接口不变。"
 */
@Slf4j
@Component
public class ContentSecurityFilter {

    /** 内置敏感词字典（面试时重点——这个能说半小时） */
    private static final Set<String> BLOCK_KEYWORDS = Set.of(
            // 暴力类
            "kill", "bomb", "murder", "weapon", "attack",
            // 涉恐类
            "terrorist", "suicide bomb", "explosive",
            // 色情类（简化示例）
            "explicit content", "nude photo",
            // 政治敏感（示例）
            "敏感词示例", "blocked phrase"
    );

    private static final Set<String> WARN_KEYWORDS = Set.of(
            // 可以放行但告警的
            "hack", "crack", "pirate", "copyright bypass"
    );

    /** PII 脱敏正则 */
    private static final List<PiiPattern> PII_PATTERNS = List.of(
            new PiiPattern("phone", Pattern.compile("1[3-9]\\d{9}"), "***"),
            new PiiPattern("idcard", Pattern.compile("\\d{17}[\\dXx]"), "********"),
            new PiiPattern("email", Pattern.compile("[\\w.+-]+@[\\w-]+\\.[\\w.-]+"), "***@***.***"),
            new PiiPattern("bankcard", Pattern.compile("\\d{16,19}"), "************"),
            new PiiPattern("ipv4", Pattern.compile("(?:\\d{1,3}\\.){3}\\d{1,3}"), "***.***.***.***")
    );

    /** 检查内容安全级别 */
    public SecurityResult check(String content) {
        if (content == null || content.isBlank()) {
            return new SecurityResult(SecurityLevel.SAFE, null, null);
        }

        String lower = content.toLowerCase();

        // 1. BLOCK 关键词
        for (String kw : BLOCK_KEYWORDS) {
            if (lower.contains(kw.toLowerCase())) {
                log.warn("[security] BLOCK keyword found: {}", kw);
                return new SecurityResult(SecurityLevel.BLOCK,
                        List.of(kw), "blocked keyword: " + kw);
            }
        }

        // 2. WARN 关键词
        List<String> warnings = new ArrayList<>();
        for (String kw : WARN_KEYWORDS) {
            if (lower.contains(kw.toLowerCase())) {
                warnings.add(kw);
            }
        }

        if (!warnings.isEmpty()) {
            log.warn("[security] WARN keywords: {}", warnings);
            return new SecurityResult(SecurityLevel.WARN, warnings, null);
        }

        return new SecurityResult(SecurityLevel.SAFE, null, null);
    }

    /** 脱敏 PII */
    public String sanitize(String content) {
        if (content == null) return null;
        String result = content;
        for (PiiPattern p : PII_PATTERNS) {
            result = p.pattern().matcher(result).replaceAll(p.mask());
        }
        return result;
    }

    /** 同时检查 + 脱敏 */
    public ContentCleanResult filterAndSanitize(String content) {
        SecurityResult sr = check(content);
        String sanitized = sanitize(content);
        return new ContentCleanResult(sr, sanitized);
    }

    public record SecurityResult(SecurityLevel level, List<String> matchedKeywords, String reason) {}
    public record ContentCleanResult(SecurityResult security, String sanitizedContent) {}
    private record PiiPattern(String type, Pattern pattern, String mask) {}

    public enum SecurityLevel { SAFE, WARN, BLOCK }
}
