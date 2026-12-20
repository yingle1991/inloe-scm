package com.inloe.poc.bid.flow;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;

/** 评标流程 REST API 请求模型。 */
public final class BidEvalFlowDtos {

    private BidEvalFlowDtos() {
    }

    public record CreateFlowRequest(
            @NotBlank @Size(max = 26) String projectId,
            @Size(max = 200) String name,
            @Size(max = 20) List<@Size(max = 255) String> subjects,
            @Min(1) @Max(30) Integer maxItems,
            @Size(max = 26) String templateId) {

        public CreateFlowRequest(String projectId, String name, List<String> subjects, Integer maxItems) {
            this(projectId, name, subjects, maxItems, null);
        }
    }

    /** 轻量流程模板保存：未提交的数字员工按默认启用/默认超时补齐；核心员工不可停用。 */
    public record SaveTemplateRequest(
            @Size(max = 26) String templateId,
            @NotBlank @Size(max = 120) String name,
            @Size(max = 500) String description,
            @Min(1) @Max(30) Integer maxItems,
            @Size(max = 20) List<@Valid StepInput> steps) {
    }

    public record StepInput(
            @NotBlank @Size(max = 64) String agentProfile,
            Boolean enabled,
            @Min(5) @Max(1800) Integer timeoutSeconds) {
    }

    /** 人工确认评分表：items / gateClauses 为空表示按数字员工生成的草案原样确认。 */
    public record ConfirmRubricRequest(
            @Size(max = 30) List<@Valid RubricItemInput> items,
            @Size(max = 30) List<@Valid GateClauseInput> gateClauses) {
    }

    public record RubricItemInput(
            @Size(max = 40) String itemId,
            @Size(max = 200) String name,
            @Size(max = 1000) String criteria,
            @Size(max = 32) String kind,
            @Min(0) Double maxScore,
            @Min(0) Double minScore) {
    }

    public record GateClauseInput(
            @Size(max = 40) String clauseId,
            @Size(max = 1000) String text,
            @Size(max = 32) String category) {
    }
}
