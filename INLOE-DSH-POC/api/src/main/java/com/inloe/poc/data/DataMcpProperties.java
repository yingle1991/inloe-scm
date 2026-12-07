package com.inloe.poc.data;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** 招采数仓 MCP 网关（zc-mcp-gateway）连接参数：令牌即身份，只读。 */
@ConfigurationProperties(prefix = "inloe.data-mcp")
public record DataMcpProperties(String url, String token, Integer timeoutSeconds, String companyName) {

    public DataMcpProperties {
        url = url == null ? "" : url.trim();
        token = token == null ? "" : token.trim();
        timeoutSeconds = timeoutSeconds == null || timeoutSeconds <= 0 ? 30 : timeoutSeconds;
        companyName = companyName == null ? "" : companyName.trim();
    }

    public boolean configured() {
        return !url.isEmpty() && !token.isEmpty();
    }
}
