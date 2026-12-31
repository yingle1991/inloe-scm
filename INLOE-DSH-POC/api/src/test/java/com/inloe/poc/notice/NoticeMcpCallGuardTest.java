package com.inloe.poc.notice;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class NoticeMcpCallGuardTest {

    @Test
    void blocksRepeatedSameArgumentsAfterThresholdAndRecoversAfterCooldown() {
        AtomicLong now = new AtomicLong(1_000L);
        NoticeMcpCallGuard guard = new NoticeMcpCallGuard(3, 30_000L, 60_000L, now::get);

        for (int i = 1; i <= 3; i++) {
            NoticeMcpCallGuard.Decision decision = guard.check("search_notice_articles", "{\"keyword\":\"光伏\"}");
            assertThat(decision.allowed()).isTrue();
            assertThat(decision.repeatedCount()).isEqualTo(i);
            now.addAndGet(1_000L);
        }

        NoticeMcpCallGuard.Decision blocked = guard.check("search_notice_articles", "{\"keyword\":\"光伏\"}");
        assertThat(blocked.allowed()).isFalse();
        assertThat(blocked.repeatedCount()).isEqualTo(4);
        assertThat(blocked.retryAfterSeconds()).isEqualTo(60);

        NoticeMcpCallGuard.Decision otherArgs = guard.check("search_notice_articles", "{\"keyword\":\"风电\"}");
        assertThat(otherArgs.allowed()).isTrue();

        NoticeMcpCallGuard.Decision otherTool = guard.check("list_notice_tags", "{\"keyword\":\"光伏\"}");
        assertThat(otherTool.allowed()).isTrue();

        now.addAndGet(59_000L);
        assertThat(guard.check("search_notice_articles", "{\"keyword\":\"光伏\"}").allowed()).isFalse();

        now.addAndGet(2_000L);
        assertThat(guard.check("search_notice_articles", "{\"keyword\":\"光伏\"}").allowed()).isTrue();
    }

    @Test
    void resetsCountAfterWindowExpires() {
        AtomicLong now = new AtomicLong(0L);
        NoticeMcpCallGuard guard = new NoticeMcpCallGuard(2, 10_000L, 5_000L, now::get);

        assertThat(guard.check("t", "{}").allowed()).isTrue();
        assertThat(guard.check("t", "{}").allowed()).isTrue();
        assertThat(guard.check("t", "{}").allowed()).isFalse();

        now.addAndGet(20_000L);
        assertThat(guard.check("t", "{}").allowed()).isTrue();
        assertThat(guard.check("t", "{}").allowed()).isTrue();
        assertThat(guard.check("t", "{}").allowed()).isFalse();
    }
}
