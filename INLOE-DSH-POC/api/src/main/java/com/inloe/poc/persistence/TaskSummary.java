package com.inloe.poc.persistence;

public record TaskSummary(
        String taskId,
        String projectId,
        String taskType,
        String agentId,
        String state,
        String stateChangedAt,
        String errorCode,
        boolean approvalRequired,
        boolean resultAvailable,
        String createdAt,
        String creator) {
}
