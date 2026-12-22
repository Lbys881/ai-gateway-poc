package com.example.aigateway.service.security;

/** 内容安全拦截异常 */
public class BlockedContentException extends RuntimeException {
    private final String keyword;
    private final ContentSecurityFilter.SecurityLevel level;

    public BlockedContentException(String keyword, ContentSecurityFilter.SecurityLevel level) {
        super("content security blocked: " + keyword);
        this.keyword = keyword;
        this.level = level;
    }

    public String getKeyword() { return keyword; }
    public ContentSecurityFilter.SecurityLevel getLevel() { return level; }
}
