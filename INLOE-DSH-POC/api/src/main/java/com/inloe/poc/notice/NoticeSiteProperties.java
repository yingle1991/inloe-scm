package com.inloe.poc.notice;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** 公开公示网站多站点爬虫配置（可在 inloe.notice-site.* 覆盖）。 */
@ConfigurationProperties(prefix = "inloe.notice-site")
public record NoticeSiteProperties(
        @DefaultValue("200") long delayMs,
        @DefaultValue("12") int timeoutSeconds,
        @DefaultValue("2") int retries,
        @DefaultValue("4") int workers,
        @DefaultValue("10") int defaultMaxItems,
        @DefaultValue("false") boolean schedulerEnabled,
        @DefaultValue("") String browserRendererUrl,
        @DefaultValue("") String browserRendererToken,
        @DefaultValue("30") int browserTimeoutSeconds,
        @DefaultValue("") String proxyUrl,
        @DefaultValue("") String proxyHosts) {

    public NoticeSiteProperties {
        delayMs = Math.max(0, delayMs);
        timeoutSeconds = Math.max(3, timeoutSeconds);
        retries = Math.max(1, retries);
        workers = Math.max(1, Math.min(workers, 12));
        defaultMaxItems = Math.max(1, Math.min(defaultMaxItems, 50));
        browserRendererUrl = browserRendererUrl == null ? "" : browserRendererUrl.trim();
        browserRendererToken = browserRendererToken == null ? "" : browserRendererToken.trim();
        browserTimeoutSeconds = Math.max(5, Math.min(browserTimeoutSeconds, 120));
        proxyUrl = proxyUrl == null ? "" : proxyUrl.trim();
        proxyHosts = proxyHosts == null ? "" : proxyHosts.trim();
    }
}
