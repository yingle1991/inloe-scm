package com.inloe.poc.persistence;

public record TaskSummary(
        String taskId,
        String projectId,
        String taskType,
        String state,
        String createdAt,
        String creator) {
}
