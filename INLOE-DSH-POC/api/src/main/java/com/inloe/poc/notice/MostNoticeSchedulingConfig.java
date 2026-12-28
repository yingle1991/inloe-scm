package com.inloe.poc.notice;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** 开启 Spring 调度以驱动 MostNoticeScheduler；可用 inloe.most-notice.scheduler-enabled=false 关闭。 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(prefix = "inloe.most-notice", name = "scheduler-enabled", havingValue = "true", matchIfMissing = true)
public class MostNoticeSchedulingConfig {
}
