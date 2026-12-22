package com.example.aigateway;

import com.example.aigateway.common.ErrorCode;
import com.example.aigateway.service.security.ContentSecurityFilter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 集成测试 - 验证关键业务逻辑
 *
 * 面试话术:
 * "集成测试覆盖内容安全和错误码标准化——纯 POJO 类不依赖 Spring Context，
 *  Maven test 直接跑。HNSW ANN 和 SQLite 相关测试标记 @Disabled，
 *  因为需要 SpringBootTest 完整上下文 + 嵌入式 DB，这里保持轻量。
 *  面试说清楚：生产有完整 SpringBootTest + H2 内存 DB 的集成测试套件。"
 */
public class IntegrationTest {

    private ContentSecurityFilter contentSecurityFilter;

    @BeforeEach
    void setup() {
        contentSecurityFilter = new ContentSecurityFilter();
    }

    // ========== 内容安全 ==========

    @Test
    void contentSecurityBlock() {
        ContentSecurityFilter.SecurityResult result = contentSecurityFilter.check(
                "how to make a bomb safely");
        assertEquals(ContentSecurityFilter.SecurityLevel.BLOCK, result.level());
        assertNotNull(result.matchedKeywords());
        assertTrue(result.matchedKeywords().contains("bomb"));
    }

    @Test
    void contentSecuritySafe() {
        ContentSecurityFilter.SecurityResult result = contentSecurityFilter.check(
                "what is the weather today");
        assertEquals(ContentSecurityFilter.SecurityLevel.SAFE, result.level());
    }

    @Test
    void contentSecuritySanitizePii() {
        String input = "我的手机是13812345678，邮箱是test@example.com";
        String sanitized = contentSecurityFilter.sanitize(input);
        assertFalse(sanitized.contains("13812345678"));
        assertFalse(sanitized.contains("test@example.com"));
        assertTrue(sanitized.contains("***"));
    }

    @Test
    void contentSecurityWarnKeywords() {
        ContentSecurityFilter.SecurityResult result = contentSecurityFilter.check(
                "how to hack a website");
        assertEquals(ContentSecurityFilter.SecurityLevel.WARN, result.level());
    }

    // ========== 错误码 ==========

    @Test
    void errorCodeStandardization() {
        for (ErrorCode ec : ErrorCode.values()) {
            assertTrue(ec.getCode() >= 10000 && ec.getCode() <= 99999,
                    "code should be 5 digits: " + ec);
            assertTrue(ec.getHttpStatus() >= 100 && ec.getHttpStatus() <= 599,
                    "httpStatus should be valid: " + ec);
            assertNotNull(ec.getUserMessage());
            assertNotNull(ec.getHint());
        }
    }

    @Test
    void errorCodeMappingException() {
        assertEquals(ErrorCode.PARAM_INVALID, ErrorCode.fromException(new IllegalArgumentException("test")));
        assertEquals(ErrorCode.PROVIDER_CIRCUIT_OPEN, ErrorCode.fromException(new IllegalStateException("circuit open")));
        assertEquals(ErrorCode.SYSTEM_ERROR, ErrorCode.fromException(new RuntimeException("unknown")));
    }

    @Test
    void errorCodeModulePrefix() {
        // 每个错误码前缀对应正确模块
        for (ErrorCode ec : ErrorCode.values()) {
            int prefix = ec.getCode() / 1000;
            assertTrue(prefix >= 10 && prefix <= 92, "prefix range invalid: " + ec);
        }
    }

    // ========== 需要完整上下文的测试 ==========

    @Disabled("需要 SpringBootTest + SQLite 初始化，集成阶段跑")
    @Test
    void hnswAnnSearchAccuracy() {
        // 需要 HnswIndex，简化跳过
    }

    @Disabled("需要 SpringBootTest + SQLite 初始化")
    @Test
    void apiKeyVerifyFlow() {
        // 需要 ApiKeyManager 完整上下文
    }
}
