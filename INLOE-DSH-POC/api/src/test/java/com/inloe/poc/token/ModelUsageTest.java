package com.inloe.poc.token;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

class ModelUsageTest {

    @Test
    void parsesDshStyleUsage() {
        ModelUsage usage = ModelUsage.fromResponse(Map.of("usage", Map.of(
                "input_tokens", 1000,
                "output_tokens", 200,
                "cache_read_tokens", 300,
                "cache_write_tokens", 50,
                "reasoning_tokens", 80)));

        assertThat(usage.inputTokens()).isEqualTo(1000);
        assertThat(usage.outputTokens()).isEqualTo(200);
        assertThat(usage.cacheReadTokens()).isEqualTo(300);
        assertThat(usage.cacheWriteTokens()).isEqualTo(50);
        assertThat(usage.reasoningTokens()).isEqualTo(80);
        assertThat(usage.hasTokens()).isTrue();
    }

    @Test
    void parsesOpenAiUsageAndSubtractsCachedTokensFromPrompt() {
        ModelUsage usage = ModelUsage.fromResponse(Map.of("usage", Map.of(
                "prompt_tokens", 1000,
                "completion_tokens", 250,
                "prompt_tokens_details", Map.of("cached_tokens", 400),
                "completion_tokens_details", Map.of("reasoning_tokens", 60))));

        assertThat(usage.inputTokens()).isEqualTo(600);
        assertThat(usage.cacheReadTokens()).isEqualTo(400);
        assertThat(usage.outputTokens()).isEqualTo(250);
        assertThat(usage.reasoningTokens()).isEqualTo(60);
    }

    @Test
    void parsesDeepSeekCacheHitTokens() {
        ModelUsage usage = ModelUsage.fromMap(Map.of(
                "prompt_tokens", 900,
                "completion_tokens", 100,
                "prompt_cache_hit_tokens", 500,
                "prompt_cache_miss_tokens", 400));

        assertThat(usage.inputTokens()).isEqualTo(400);
        assertThat(usage.cacheReadTokens()).isEqualTo(500);
        assertThat(usage.outputTokens()).isEqualTo(100);
    }

    @Test
    void missingOrZeroUsageIsEmpty() {
        assertThat(ModelUsage.fromResponse(null)).isEqualTo(ModelUsage.EMPTY);
        assertThat(ModelUsage.fromResponse(Map.of())).isEqualTo(ModelUsage.EMPTY);
        assertThat(ModelUsage.fromResponse(Map.of("usage", Map.of("prompt_tokens", 0))).hasTokens()).isFalse();
    }
}
