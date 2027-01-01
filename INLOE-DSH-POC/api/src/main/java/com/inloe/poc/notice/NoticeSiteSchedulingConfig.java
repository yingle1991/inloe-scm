package com.inloe.poc.notice;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** 公开公示网站定时爬取开关：默认关闭，显式 inloe.notice-site.scheduler-enabled=true 才启用调度。 */
@Configuration
public class NoticeSiteSchedulingConfig {

    private static final Logger log = LoggerFactory.getLogger(NoticeSiteSchedulingConfig.class);

    @Configuration
    @EnableScheduling
    @ConditionalOnProperty(prefix = "inloe.notice-site", name = "scheduler-enabled", havingValue = "true", matchIfMissing = false)
    static class Enabled {
    }

    /** 调度关闭时明示日志；不注册调度器、不查公告表、不爬取。 */
    @Configuration
    @ConditionalOnProperty(prefix = "inloe.notice-site", name = "scheduler-enabled", havingValue = "false", matchIfMissing = true)
    static class DisabledNotice {
        @Bean
        String noticeSiteSchedulerDisabledNotice() {
            log.info("公开公示网站定时爬取已禁用（inloe.notice-site.scheduler-enabled=false），不查表不爬取");
            return "disabled";
        }
    }
}
