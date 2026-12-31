package com.inloe.poc.token;

import java.util.Map;

/** 从 OpenAI 兼容响应或 DSH 风格 usage 对象归一化 token 用量。 */
public record ModelUsage(
        long inputTokens,
        long outputTokens,
        long cacheReadTokens,
        long cacheWriteTokens,
        long reasoningTokens) {

    public static final ModelUsage EMPTY = new ModelUsage(0, 0, 0, 0, 0);

    public boolean hasTokens() {
        return inputTokens > 0 || outputTokens > 0 || cacheReadTokens > 0
                || cacheWriteTokens > 0 || reasoningTokens > 0;
    }

    public static ModelUsage fromResponse(Map<?, ?> response) {
        if (response == null) {
            return EMPTY;
        }
        Object usage = response.get("usage");
        return usage instanceof Map<?, ?> map ? fromMap(map) : EMPTY;
    }

    public static ModelUsage fromMap(Map<?, ?> usage) {
        if (usage == null || usage.isEmpty()) {
            return EMPTY;
        }
        Long input = first(usage, "input_tokens", "inputTokens");
        Long prompt = first(usage, "prompt_tokens", "promptTokens");
        Long output = first(usage, "output_tokens", "outputTokens", "completion_tokens", "completionTokens");
        Long cacheRead = first(usage,
                "cache_read_tokens", "cacheReadTokens", "cache_read_input_tokens",
                "cached_tokens", "cachedTokens", "prompt_cache_hit_tokens", "promptCacheHitTokens");
        if (cacheRead == null) {
            cacheRead = nested(usage, "prompt_tokens_details", "cached_tokens");
        }
        Long cacheWrite = first(usage,
                "cache_write_tokens", "cacheWriteTokens", "cache_creation_input_tokens",
                "prompt_cache_write_tokens", "promptCacheWriteTokens");
        if (cacheWrite == null) {
            cacheWrite = nested(usage, "prompt_tokens_details", "cache_creation_tokens");
        }
        Long reasoning = first(usage, "reasoning_tokens", "reasoningTokens");
        if (reasoning == null) {
            reasoning = nested(usage, "completion_tokens_details", "reasoning_tokens");
        }
        long cacheReadTokens = nonNegative(cacheRead);
        long normalizedInput;
        if (input != null) {
            normalizedInput = nonNegative(input);
        } else if (prompt != null) {
            // OpenAI prompt_tokens 含缓存命中部分，拆分后保证 input + cacheRead == prompt
            normalizedInput = Math.max(0, nonNegative(prompt) - cacheReadTokens);
        } else {
            normalizedInput = nonNegative(first(usage, "prompt_cache_miss_tokens", "promptCacheMissTokens"));
        }
        return new ModelUsage(
                normalizedInput,
                nonNegative(output),
                cacheReadTokens,
                nonNegative(cacheWrite),
                nonNegative(reasoning));
    }

    private static Long first(Map<?, ?> map, String... keys) {
        for (String key : keys) {
            Long value = longValue(map.get(key));
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private static Long nested(Map<?, ?> map, String parentKey, String childKey) {
        Object parent = map.get(parentKey);
        if (parent instanceof Map<?, ?> nested) {
            return longValue(nested.get(childKey));
        }
        return null;
    }

    private static Long longValue(Object raw) {
        if (raw instanceof Number number) {
            return number.longValue();
        }
        if (raw instanceof String text && !text.isBlank()) {
            try {
                return Long.parseLong(text.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static long nonNegative(Long value) {
        return value == null || value < 0 ? 0 : value;
    }
}
