package com.inloe.poc.notice;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** 科技部通知公告爬虫配置（默认间隔与超时可在 inloe.most-notice.* 覆盖）。 */
@ConfigurationProperties(prefix = "inloe.most-notice")
public record MostNoticeProperties(
        @DefaultValue("https://service.most.gov.cn") String baseUrl,
        @DefaultValue("250") long delayMs,
        @DefaultValue("20") int timeoutSeconds,
        @DefaultValue("2") int retries,
        @DefaultValue("true") boolean schedulerEnabled) {

    public MostNoticeProperties {
        baseUrl = baseUrl == null || baseUrl.isBlank() ? "https://service.most.gov.cn" : baseUrl.replaceAll("/+$", "");
        delayMs = Math.max(0, delayMs);
        timeoutSeconds = Math.max(3, timeoutSeconds);
        retries = Math.max(1, retries);
    }
}
