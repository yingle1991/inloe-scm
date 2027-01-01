package com.inloe.poc.notice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class NoticeSiteSchedulerSwitchTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withBean(NoticeSiteRepository.class, () -> mock(NoticeSiteRepository.class))
            .withBean(NoticeSiteCrawlService.class, () -> mock(NoticeSiteCrawlService.class))
            .withUserConfiguration(NoticeSiteScheduler.class, NoticeSiteSchedulingConfig.class);

    @Test
    void disabledByDefaultDoesNotRegisterScheduler() {
        runner.run(ctx -> {
            assertThat(ctx).doesNotHaveBean(NoticeSiteScheduler.class);
            assertThat(ctx).hasBean("noticeSiteSchedulerDisabledNotice");
        });
    }

    @Test
    void explicitFalseDoesNotRegisterScheduler() {
        runner.withPropertyValues("inloe.notice-site.scheduler-enabled=false").run(ctx -> {
            assertThat(ctx).doesNotHaveBean(NoticeSiteScheduler.class);
            assertThat(ctx).hasBean("noticeSiteSchedulerDisabledNotice");
        });
    }

    @Test
    void explicitTrueRegistersScheduler() {
        runner.withPropertyValues("inloe.notice-site.scheduler-enabled=true").run(ctx -> {
            assertThat(ctx).hasSingleBean(NoticeSiteScheduler.class);
            assertThat(ctx).doesNotHaveBean("noticeSiteSchedulerDisabledNotice");
        });
    }
}
