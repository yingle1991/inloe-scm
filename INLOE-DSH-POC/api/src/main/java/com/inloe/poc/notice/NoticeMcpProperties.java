package com.inloe.poc.notice;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** 公开公示资讯只读 MCP 配置：Bearer 令牌只从环境变量/Secret 注入。 */
@ConfigurationProperties(prefix = "inloe.notice-mcp")
public record NoticeMcpProperties(
        @DefaultValue("") String token,
        @DefaultValue("10") int defaultPageSize,
        @DefaultValue("50") int maxPageSize,
        @DefaultValue("2000") int searchContentChars,
        @DefaultValue("6000") int detailContentChars,
        @DefaultValue("20000") int maxDetailContentChars) {

    public NoticeMcpProperties {
        token = token == null ? "" : token.trim();
        maxPageSize = Math.max(1, Math.min(maxPageSize, 100));
        defaultPageSize = Math.max(1, Math.min(defaultPageSize, maxPageSize));
        maxDetailContentChars = Math.max(500, Math.min(maxDetailContentChars, 50_000));
        detailContentChars = Math.max(200, Math.min(detailContentChars, maxDetailContentChars));
        searchContentChars = Math.max(200, Math.min(searchContentChars, maxDetailContentChars));
    }

    public boolean configured() {
        return !token.isEmpty();
    }
}
