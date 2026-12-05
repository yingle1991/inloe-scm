package com.inloe.poc.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 网关连接配置。baseUrl 指向 INLOE 自建的 DSH Gateway（不是 DSH 官方模块）。
 */
@ConfigurationProperties(prefix = "inloe.gateway")
public record GatewayProperties(String baseUrl, String tenantId, int timeoutSeconds, int detailTimeoutSeconds) {

    public GatewayProperties {
        if (baseUrl == null) {
            baseUrl = "http://inloe-dsh-gateway:8090";
        }
        if (tenantId == null) {
            tenantId = "tenant_001";
        }
        if (timeoutSeconds <= 0) {
            timeoutSeconds = 10;
        }
        if (detailTimeoutSeconds <= 0) {
            detailTimeoutSeconds = 2;
        }
    }
}
