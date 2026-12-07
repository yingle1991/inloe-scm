package com.inloe.poc.ask;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class AskRateLimiterTest {

    @Test
    void allowsWithinWindowThenRejects() {
        AskRateLimiter limiter = new AskRateLimiter(new AskProperties(3, 8));

        assertThat(limiter.allow("tenant_001:usr_1")).isTrue();
        assertThat(limiter.allow("tenant_001:usr_1")).isTrue();
        assertThat(limiter.allow("tenant_001:usr_1")).isTrue();
        assertThat(limiter.allow("tenant_001:usr_1")).isFalse();
        assertThat(limiter.allow("tenant_001:usr_2")).isTrue();
    }
}
