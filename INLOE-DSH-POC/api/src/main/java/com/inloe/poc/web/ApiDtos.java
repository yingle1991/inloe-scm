package com.inloe.poc.web;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;

/**
 * 对外 API 的请求/响应模型，与网关内部契约解耦。
 */
public final class ApiDtos {

    private ApiDtos() {
    }

    public record CreateTaskRequest(
            @NotBlank @Size(max = 26) String tenantId,
            @Size(max = 26) String projectId,
            @NotBlank @Size(max = 48) String taskType,
            @NotBlank @Size(max = 64) String agentProfile,
            @NotBlank @Size(max = 64) String clientRequestId,
            @NotNull @Valid Input input,
            @Valid Context context) {

        public record Input(
                @Size(max = 64) List<String> fileIds,
                @Size(max = 20000) String requirements,
                @Size(max = 64) String documentId,
                @Size(max = 16) List<@Valid HistoryTurn> history,
                @Valid PageContext pageContext) {

            public Input(List<String> fileIds, String requirements, String documentId,
                    List<HistoryTurn> history) {
                this(fileIds, requirements, documentId, history, null);
            }

            /** 问数多轮上下文：只作模型参考，服务端已裁剪长度与轮数。 */
            public record HistoryTurn(
                    @NotBlank @Pattern(regexp = "user|assistant") String role,
                    @NotBlank @Size(max = 4000) String content) {
            }

            /** 当前页面上下文：key/label 只取服务端页面白名单，客户端文本不进入提示词。 */
            public record PageContext(
                    @Size(max = 32) String key,
                    @Size(max = 32) String label) {
            }
        }

        public record Context(
                @Size(max = 64) String knowledgeScope,
                Boolean approvalRequired,
                @Size(max = 32) List<String> toolAllowlist,
                @Size(max = 64) String deadlineAt,
                @Size(max = 26) String checklistProfileId,
                Integer checklistVersion,
                @Valid Checklist checklist,
                @Size(max = 32) String modelProviderId,
                @Size(max = 64) String model,
                @DecimalMin("0") @Digits(integer = 16, fraction = 2) BigDecimal budgetAmount,
                @DecimalMin("0") @Digits(integer = 16, fraction = 2) BigDecimal controlPrice,
                @DecimalMin("0") @Digits(integer = 16, fraction = 2) BigDecimal quoteAmount) {
        }

        /** 清单快照由服务端按租户/企业解析后写入，客户端传入的值会被覆盖。 */
        public record Checklist(
                @Size(max = 26) String profileId,
                Integer version,
                @Size(max = 300) List<@Valid ChecklistItem> items) {
        }

        public record ChecklistItem(
                @NotBlank @Size(max = 26) String itemId,
                @Size(max = 64) String group,
                @Size(max = 64) String clause,
                @NotBlank @Size(max = 2000) String content,
                @Size(max = 128) String consequence,
                @Size(max = 512) String keywords) {
        }
    }

    public record ApprovalRequest(
            @NotBlank @Size(max = 64) String approvalId,
            @NotBlank @Pattern(regexp = "approve|reject") String decision,
            @Size(max = 64) String reviewerId,
            @Size(max = 2000) String reason) {
    }

    /** 直传预签名：客户端先声明文件元数据，服务端签发 PUT URL 并登记元数据。 */
    public record PresignRequest(
            @NotBlank @Size(max = 26) String projectId,
            @NotBlank @Size(max = 255) String filename,
            @NotBlank @Size(max = 128) String contentType,
            @NotNull @Min(1) Long sizeBytes,
            @NotBlank @Pattern(regexp = "[0-9a-fA-F]{64}") String sha256) {
    }

    public record CreateTaskResponse(String taskId, String state, boolean replayed, String eventsUrl) {
    }
}
