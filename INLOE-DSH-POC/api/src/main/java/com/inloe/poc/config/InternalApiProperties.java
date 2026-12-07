package com.inloe.poc.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 内部工具通道配置。token-secret 为 Java 与网关共享的 HMAC 密钥，缺失时退化为单次启动随机密钥。
 */
@ConfigurationProperties(prefix = "inloe.internal")
public record InternalApiProperties(String tokenSecret, int clockSkewSeconds) {

    public InternalApiProperties {
        if (clockSkewSeconds <= 0) {
            clockSkewSeconds = 60;
        }
    }
}
