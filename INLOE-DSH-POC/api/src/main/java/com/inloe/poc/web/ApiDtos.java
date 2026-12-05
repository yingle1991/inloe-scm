package com.inloe.poc.web;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * 对外 API 的请求/响应模型，与网关内部契约解耦。
 */
public final class ApiDtos {

    private ApiDtos() {
    }

    public record CreateTaskRequest(
            @NotBlank @Size(max = 26) String tenantId,
            @NotBlank @Size(max = 26) String projectId,
            @NotBlank @Size(max = 48) String taskType,
            @NotBlank @Size(max = 64) String agentProfile,
            @NotBlank @Size(max = 64) String clientRequestId,
            @NotNull @Valid Input input,
            @Valid Context context) {

        public record Input(
                @Size(max = 64) List<String> fileIds,
                @Size(max = 20000) String requirements) {
        }

        public record Context(
                @Size(max = 64) String knowledgeScope,
                Boolean approvalRequired,
                @Size(max = 32) List<String> toolAllowlist,
                @Size(max = 64) String deadlineAt) {
        }
    }

    public record ApprovalRequest(
            @NotBlank @Size(max = 64) String approvalId,
            @NotBlank @Pattern(regexp = "approve|reject") String decision,
            @Size(max = 64) String reviewerId,
            @Size(max = 2000) String reason) {
    }

    public record CreateTaskResponse(String taskId, String state, boolean replayed, String eventsUrl) {
    }
}
