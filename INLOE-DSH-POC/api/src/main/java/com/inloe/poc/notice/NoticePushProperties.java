package com.inloe.poc.notice;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** 公开公示资讯推送配置：目标端点与令牌通过环境变量/Secret 注入，不写死到代码。 */
@ConfigurationProperties(prefix = "inloe.notice-push")
public record NoticePushProperties(
        @DefaultValue("http://192.168.1.252:3000/api/admin/documents/bulk") String url,
        @DefaultValue("") String token,
        @DefaultValue("") String proxyUrl,
        @DefaultValue("50") int batchSize,
        @DefaultValue("30") int timeoutSeconds,
        @DefaultValue("2") int maxAttempts,
        @DefaultValue("500") long retryDelayMs) {

    public NoticePushProperties {
        url = url == null ? "" : url.trim();
        token = token == null ? "" : token.trim();
        proxyUrl = proxyUrl == null ? "" : proxyUrl.trim();
        batchSize = Math.max(1, Math.min(batchSize, 200));
        timeoutSeconds = Math.max(5, Math.min(timeoutSeconds, 300));
        maxAttempts = Math.max(1, Math.min(maxAttempts, 5));
        retryDelayMs = Math.max(0, Math.min(retryDelayMs, 10_000));
    }

    public boolean configured() {
        return !url.isEmpty() && !token.isEmpty();
    }
}
