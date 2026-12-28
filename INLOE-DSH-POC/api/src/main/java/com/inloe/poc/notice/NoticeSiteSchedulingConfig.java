package com.inloe.poc.notice;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** 开启 Spring 调度以驱动公开公示网站定时爬取；可用 inloe.notice-site.scheduler-enabled=false 关闭。 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(prefix = "inloe.notice-site", name = "scheduler-enabled", havingValue = "true", matchIfMissing = true)
public class NoticeSiteSchedulingConfig {
}
