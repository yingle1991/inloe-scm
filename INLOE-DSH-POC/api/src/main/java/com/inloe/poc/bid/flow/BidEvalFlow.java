package com.inloe.poc.bid.flow;

import java.time.LocalDateTime;
import java.util.Map;

/** bid_eval_flow 记录：五阶段编排实例。state 为动态 JSON 快照，input 为创建入参快照。 */
public record BidEvalFlow(
        String flowId,
        String tenantId,
        String projectId,
        String orgId,
        String name,
        String status,
        String currentStage,
        String rubricStatus,
        Map<String, Object> input,
        Map<String, Object> state,
        String errorCode,
        String errorMessage,
        String createdBy,
        String createdByRole,
        String createdByName,
        String cancelledBy,
        LocalDateTime createdAt,
        LocalDateTime updatedAt,
        LocalDateTime startedAt,
        LocalDateTime finishedAt) {

    public static final String RUNNING = "RUNNING";
    public static final String AWAITING_RUBRIC = "AWAITING_RUBRIC";
    public static final String COMPLETED = "COMPLETED";
    public static final String FAILED = "FAILED";
    public static final String CANCELLED = "CANCELLED";

    public boolean terminal() {
        return COMPLETED.equals(status) || FAILED.equals(status) || CANCELLED.equals(status);
    }
}
