package com.inloe.poc.bid.writing;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 标书撰写参数：模型通道、证据检索范围与章节字数下限。
 * 模型服务商与密钥统一来自平台模型设置，不在本配置保存任何密钥。
 */
@ConfigurationProperties(prefix = "inloe.bid-writing")
public record BidWritingProperties(
        Boolean enabled,
        Integer timeoutSeconds,
        Integer maxTokens,
        Integer maxChapters,
        Integer maxClauses,
        Integer maxKbChunks,
        Integer sectionMinWords,
        Integer defaultTargetWords,
        Boolean disableThinking) {

    public BidWritingProperties {
        enabled = enabled == null ? Boolean.TRUE : enabled;
        timeoutSeconds = timeoutSeconds == null || timeoutSeconds <= 0 ? 240 : timeoutSeconds;
        maxTokens = maxTokens == null || maxTokens <= 0 ? 2048 : maxTokens;
        maxChapters = maxChapters == null || maxChapters <= 0 ? 24 : maxChapters;
        maxClauses = maxClauses == null || maxClauses <= 0 ? 24 : maxClauses;
        maxKbChunks = maxKbChunks == null || maxKbChunks <= 0 ? 4 : maxKbChunks;
        sectionMinWords = sectionMinWords == null || sectionMinWords <= 0 ? 600 : sectionMinWords;
        defaultTargetWords = defaultTargetWords == null || defaultTargetWords <= 0 ? 1200 : defaultTargetWords;
        disableThinking = disableThinking == null ? Boolean.TRUE : disableThinking;
    }
}
