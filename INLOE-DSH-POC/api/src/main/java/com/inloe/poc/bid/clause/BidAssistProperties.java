package com.inloe.poc.bid.clause;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 模型消歧通道参数：只补规则未命中的须知/资格/评审块，任何异常都退回纯规则。
 */
@ConfigurationProperties(prefix = "inloe.bid-assist")
public record BidAssistProperties(
        Boolean enabled,
        Integer timeoutSeconds,
        Integer cooldownSeconds,
        Integer maxBlocks,
        Integer batchItems,
        Integer batchChars,
        Double minConfidence) {

    public BidAssistProperties {
        enabled = enabled == null ? Boolean.TRUE : enabled;
        timeoutSeconds = timeoutSeconds == null || timeoutSeconds <= 0 ? 20 : timeoutSeconds;
        cooldownSeconds = cooldownSeconds == null || cooldownSeconds < 0 ? 60 : cooldownSeconds;
        maxBlocks = maxBlocks == null || maxBlocks <= 0 ? 240 : maxBlocks;
        batchItems = batchItems == null || batchItems <= 0 ? 12 : batchItems;
        batchChars = batchChars == null || batchChars <= 0 ? 4500 : batchChars;
        minConfidence = minConfidence == null || minConfidence < 0 || minConfidence > 1 ? 0.6 : minConfidence;
    }
}
