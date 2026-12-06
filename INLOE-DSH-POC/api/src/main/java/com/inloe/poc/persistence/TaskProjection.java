package com.inloe.poc.persistence;

import java.time.Instant;
import java.util.Map;

/**
 * 任务详情本地投影（bid_task），供网关不可用时降级返回。
 */
public record TaskProjection(
        String taskId,
        String projectId,
        String taskType,
        String agentProfile,
        String state,
        Instant stateChangedAt,
        boolean approvalRequired,
        String errorCode,
        Map<String, Object> result,
        int toolCallCount,
        int resultSchemaVersion) {
}
