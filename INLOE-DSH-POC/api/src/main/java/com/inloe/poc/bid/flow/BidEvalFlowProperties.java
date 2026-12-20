package com.inloe.poc.bid.flow;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 标书评标流程编排配置。步骤超时按单次 BBMG 数字员工任务计算，DSH 真实模型可按需调大。
 */
@ConfigurationProperties(prefix = "inloe.bid-flow")
public record BidEvalFlowProperties(
        int stepTimeoutSeconds,
        int pollIntervalMs,
        int maxDocuments,
        int maxRubricItems,
        int maxBidders,
        String gatewayProjectId,
        int workerThreads) {

    public BidEvalFlowProperties {
        if (stepTimeoutSeconds <= 0) {
            stepTimeoutSeconds = 300;
        }
        if (pollIntervalMs <= 0) {
            pollIntervalMs = 400;
        }
        if (maxDocuments <= 0) {
            maxDocuments = 8;
        }
        if (maxRubricItems <= 0) {
            maxRubricItems = 10;
        }
        if (maxBidders <= 0) {
            maxBidders = 5;
        }
        if (gatewayProjectId == null || gatewayProjectId.isBlank()) {
            gatewayProjectId = "project_001";
        }
        if (workerThreads <= 0) {
            workerThreads = 2;
        }
    }
}
