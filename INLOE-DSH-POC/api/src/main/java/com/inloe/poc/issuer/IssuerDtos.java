package com.inloe.poc.issuer;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 招标侧采购文件发布前审查 API 的请求/响应模型（契约见 docs/issuer-api-contract.md）。
 * 招标侧新接口一律 DTO 化，不沿用全仓 Map 贯穿的旧账（dev-plan §5.1）。
 */
public final class IssuerDtos {

    private IssuerDtos() {
    }

    /** 统一错误体：code 为机器可读错误码，message 为人话说明。 */
    public record ApiError(String code, String message) {
    }

    public record Page<T>(List<T> items, int page, int size, long total) {
    }

    // ------------------------------------------------------------------ 审查任务

    /**
     * 创建审查：documentType 为文件类型分流入口
     * （TENDER 完整采购文件 / INQUIRY 询价公告 / REQUIREMENT_ATTACHMENT 需求附件 /
     * DISPOSAL 处置文件），不传默认 TENDER 兼容旧调用。
     */
    public record CreateReviewRequest(
            @NotBlank @Size(max = 255) String title,
            @Size(max = 26) String projectId,
            @Size(max = 32) String purchaseMethod,
            @Pattern(regexp = "工程|货物|服务") String category,
            @DecimalMin("0") BigDecimal budgetAmount,
            @Pattern(regexp = "TENDER|INQUIRY|REQUIREMENT_ATTACHMENT|DISPOSAL") String documentType,
            Map<String, Object> metadata) {
    }

    public record ReviewView(
            String reviewId,
            String title,
            String projectId,
            String purchaseMethod,
            String category,
            BigDecimal budgetAmount,
            String documentType,
            String ownerUserId,
            String status,
            String currentDocumentId,
            int currentVersionNo,
            String lockedReleaseId,
            String overallConclusion,
            Instant createdAt,
            Instant updatedAt) {
    }

    public record VoidReviewRequest(@NotBlank @Size(max = 1000) String reason) {
    }

    /** 原件存储校验结果：对象键、登记哈希与对象实际哈希是否一致（会签一致性证据）。 */
    public record DocumentVerifyView(
            String documentId,
            String filename,
            String storageKey,
            boolean stored,
            String registeredHash,
            String actualHash,
            boolean hashMatch,
            long sizeBytes) {
    }

    // ------------------------------------------------------------------ 审查执行

    /** 发起审查：documentType 可选覆盖创建时的文件类型（建单时选错可在首轮纠正）。 */
    public record StartRunRequest(
            @Size(max = 26) String documentId,
            @Size(max = 26) String ruleReleaseId,
            @Pattern(regexp = "TENDER|INQUIRY|REQUIREMENT_ATTACHMENT|DISPOSAL") String documentType) {
    }

    public record RunView(
            String runId,
            String reviewId,
            int roundNo,
            String documentId,
            String contentHash,
            String ruleReleaseId,
            String status,
            CoverageView coverage,
            String errorMessage,
            Instant startedAt,
            Instant finishedAt) {
    }

    /**
     * 覆盖范围声明：本轮查了什么、没查什么，未覆盖明示（责任边界）。
     * notices 为单列提示（文件类型分流口径、关键日期不在文件内等），
     * 不混入未判定、不落命中。
     */
    public record CoverageView(
            int totalRules,
            int enabledRules,
            int disabledRules,
            Map<String, Integer> byJudgeType,
            Map<String, Integer> byOutcome,
            List<String> unjudgedReasons,
            List<String> notices,
            /** C 类未判定-需外部数据预警逐条清单（#70）：不算通过/命中，不升级结论。旧快照无此字段为 null。 */
            List<String> externalDataWarnings,
            /** 本轮模型调用计量汇总（#76）：旧快照无此字段为 null，明示未计量。 */
            ModelCallSummaryView modelCalls) {
    }

    /** 模型调用计量汇总：次数/成功/失败/拆批重试/总耗时/token（端点未返回 usage 时 token 为 null）。 */
    public record ModelCallSummaryView(
            int totalCalls,
            int successCalls,
            int failedCalls,
            int retryCalls,
            long totalDurationMs,
            Integer promptTokens,
            Integer completionTokens,
            Integer totalTokens,
            boolean usageReported,
            String summaryLine) {
    }

    public record RuleResultView(
            String ruleId,
            String checkpointId,
            String outcome,
            String reason,
            int findingCount) {
    }

    public record FactView(
            String fieldName,
            String valueText,
            BigDecimal valueNum,
            Instant valueDate,
            String unit,
            BigDecimal confidence,
            String sourceKind,
            String locator,
            String evidenceQuote,
            String correctedBy,
            String originalValue) {
    }

    /** 经办修正关键字段：改事实快照+留痕，不回写原文；修正后提示重跑。 */
    public record CorrectFactRequest(
            @NotBlank @Size(max = 512) String valueText,
            @Size(max = 1000) String reason) {
    }

    // ------------------------------------------------------------------ 命中确认

    public record FindingView(
            String findingId,
            String reviewId,
            String runId,
            String ruleId,
            String checkpointId,
            String ruleName,
            String riskLevel,
            String disposition,
            String judgeType,
            String certainty,
            String thresholdKind,
            String verdict,
            String locator,
            String evidenceQuote,
            String measuredValue,
            String thresholdValue,
            String basis,
            String suggestion,
            String confirmAction,
            String confirmBy,
            Instant confirmAt,
            String confirmReason,
            String rectifyStatus,
            String recheckResult,
            Instant createdAt) {
    }

    /** 逐条确认三选一：accept 采纳 / reject 驳回（理由必填）/ keep 说明保留（说明必填）。 */
    public record ConfirmRequest(
            @NotBlank @Pattern(regexp = "accept|reject|keep") String action,
            @Size(max = 2000) String reason,
            Long version) {
    }

    /** 批量确认护栏：仅同规则同判定点、单批上限 20 条、逐条落事件。 */
    public record BatchConfirmRequest(
            @NotEmpty @Size(max = 20) List<@Size(max = 26) String> findingIds,
            @NotBlank @Pattern(regexp = "accept|reject|keep") String action,
            @Size(max = 2000) String reason) {
    }

    public record RectifyRequest(
            @NotBlank @Pattern(regexp = "pending|partial|done|kept") String rectifyStatus,
            @Size(max = 26) String rectifyDocumentId,
            @Size(max = 2000) String note) {
    }

    public record FindingEventView(
            String eventId,
            String findingId,
            String action,
            String fromStatus,
            String toStatus,
            String reason,
            String operatorId,
            Instant createdAt) {
    }

    // ------------------------------------------------------------------ 复审 diff

    /** 四组：新增 / 存续 / 疑似已整改待确认 / 待人工关联。 */
    public record DiffView(
            String fromRunId,
            String toRunId,
            List<FindingView> added,
            List<FindingView> persisting,
            List<FindingView> suspectedFixed,
            List<FindingView> needsManualLink) {
    }

    // ------------------------------------------------------------------ 报告导出

    /** 会签摘要：四级计数/未闭环/整改状态/文件哈希，供会签材料挂载。 */
    public record SummaryView(
            String reviewId,
            String title,
            String overallConclusion,
            String ruleReleaseId,
            String documentId,
            String contentHash,
            Map<String, Integer> byRiskLevel,
            Map<String, Integer> byDisposition,
            int unclosedCount,
            int rectifiedCount,
            CoverageView coverage) {
    }

    public record ExportRequest(
            @NotBlank @Pattern(regexp = "html|csv|pdf") String format,
            @Size(max = 255) String purpose) {
    }

    public record ExportView(
            String exportId,
            String reviewId,
            String runId,
            String format,
            String purpose,
            String fileHash,
            String exportedBy,
            Instant createdAt) {
    }

    // ------------------------------------------------------------------ 规则库

    public record RuleView(
            String ruleId,
            String name,
            String part,
            String dimension,
            String riskLevel,
            String judgeType,
            List<String> applicableMethods,
            List<String> applicableCategories,
            List<String> legalBasis,
            List<String> enterpriseBasis,
            String violationExample,
            String suggestionTemplate,
            String source,
            boolean enabled,
            String ontologyLayer,
            String ontologyLayerName,
            /** 判定接线状态（#70）：B 类已接语义判定/C 类需外部数据预警/A 类硬规则。 */
            String judgeStatusLabel,
            List<CheckpointView> checkpoints) {
    }

    public record CheckpointView(
            String checkpointId,
            String ruleId,
            String executorType,
            String thresholdKind,
            Map<String, Object> params,
            boolean enabled) {
    }

    public record UpdateRuleRequest(
            @Size(max = 255) String name,
            @Pattern(regexp = "fatal|serious|general|advice") String riskLevel,
            @Pattern(regexp = "A|B|C") String judgeType,
            @Size(max = 2000) String suggestionTemplate) {
    }

    public record ToggleRuleRequest(
            boolean enabled,
            @NotBlank @Size(max = 1000) String reason) {
    }

    /** 阈值配置：法规红线类变更须填依据（basis 必填，服务层按 threshold_kind 校验）。 */
    public record UpdateThresholdRequest(
            Map<String, Object> params,
            @Size(max = 1000) String basis,
            @Size(max = 1000) String reason) {
    }

    public record CreateReleaseRequest(
            @NotBlank @Size(max = 32) String versionNo,
            @Size(max = 2000) String changeNote) {
    }

    public record RuleReleaseView(
            String releaseId,
            String versionNo,
            String changeNote,
            String submittedBy,
            String reviewedBy,
            Instant publishedAt,
            Instant effectiveFrom,
            Instant effectiveTo) {
    }

    // ------------------------------------------------------------------ 待办

    public record TodoView(
            String reviewId,
            String title,
            String todoType,
            int pendingCount,
            boolean overdue,
            Instant since) {
    }
}
