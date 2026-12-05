package com.inloe.poc.web;

import java.util.List;

/**
 * 对外 API 的请求/响应模型，与网关内部契约解耦。
 */
public final class ApiDtos {

    private ApiDtos() {
    }

    public record CreateTaskRequest(
            String tenantId,
            String projectId,
            String taskType,
            String agentProfile,
            String clientRequestId,
            Input input,
            Context context) {

        public record Input(List<String> fileIds, String requirements) {
        }

        public record Context(String knowledgeScope, Boolean approvalRequired, List<String> toolAllowlist, String deadlineAt) {
        }
    }

    public record ApprovalRequest(String approvalId, String decision, String reviewerId, String reason) {
    }

    public record CreateTaskResponse(String taskId, String state, boolean replayed, String eventsUrl) {
    }
}