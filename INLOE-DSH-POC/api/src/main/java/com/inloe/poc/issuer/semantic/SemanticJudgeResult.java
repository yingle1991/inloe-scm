package com.inloe.poc.issuer.semantic;

import com.inloe.poc.issuer.engine.CheckResult;
import java.util.List;
import java.util.Locale;

/**
 * 单条 B 类规则的语义判定结果，与 engine/CheckResult 对齐：
 * 有疑似 → HIT + SUSPECT（绝不 HARD 定性）；已判定无疑似 → PASS + SUSPECT
 * （语义未发现不等于合规定性）；未启用/未接入/调用失败 → UNJUDGED + SUSPECT；
 * 映射条（4.1.1/4.1.4）不独立判定 → NA + SUSPECT（去重，命中看主规则）。
 */
public record SemanticJudgeResult(
        Status status,
        SemanticRule rule,
        List<SemanticFinding> findings,
        String message,
        String source) {

    public enum Status {
        JUDGED, UNJUDGED, MAPPED
    }

    public SemanticJudgeResult {
        findings = findings == null ? List.of() : List.copyOf(findings);
        if (status != Status.JUDGED && !findings.isEmpty()) {
            throw new IllegalArgumentException("未判定/映射状态不得携带疑似列表");
        }
    }

    public static SemanticJudgeResult judged(SemanticRule rule, List<SemanticFinding> findings,
            String source) {
        String msg = findings == null || findings.isEmpty()
                ? "语义判定未发现疑似（仅表示本片段未检出，不作合规定性）"
                : "语义判定发现 " + findings.size() + " 条疑似，待人工确认";
        return new SemanticJudgeResult(Status.JUDGED, rule, findings, msg, source);
    }

    /** 已判定但需带口径说明（如预筛未召回、汇总未触发），message 原样保留。 */
    public static SemanticJudgeResult judged(SemanticRule rule, List<SemanticFinding> findings,
            String source, String message) {
        return new SemanticJudgeResult(Status.JUDGED, rule, findings, message, source);
    }

    public static SemanticJudgeResult unjudged(SemanticRule rule, String reason, String source) {
        return new SemanticJudgeResult(Status.UNJUDGED, rule, List.of(), reason, source);
    }

    /** 映射条占位结果：不独立判定、不单独报 HIT，避免与主规则双报。 */
    public static SemanticJudgeResult mapped(SemanticRule rule, String source) {
        return new SemanticJudgeResult(Status.MAPPED, rule, List.of(),
                "映射至主规则 " + rule.mappedToCode() + "，不独立判定（去重，保留风险标签）；"
                        + "命中与证据见主规则 " + rule.mappedToCode() + " 的结果",
                source);
    }

    /** 归一为现有引擎结果结构，供后续接入 RuleEngine/落库时复用。 */
    public List<CheckResult> toCheckResults() {
        String checkpointId = rule.code() + "#1";
        if (status == Status.MAPPED) {
            return List.of(new CheckResult(rule.code(), checkpointId,
                    CheckResult.Outcome.NA, CheckResult.Certainty.SUSPECT,
                    null, null, message, null));
        }
        if (status == Status.UNJUDGED) {
            return List.of(new CheckResult(rule.code(), checkpointId,
                    CheckResult.Outcome.UNJUDGED, CheckResult.Certainty.SUSPECT,
                    null, null, message, null));
        }
        if (findings.isEmpty()) {
            return List.of(new CheckResult(rule.code(), checkpointId,
                    CheckResult.Outcome.PASS, CheckResult.Certainty.SUSPECT,
                    null, null, message, null));
        }
        java.util.concurrent.atomic.AtomicInteger seq = new java.util.concurrent.atomic.AtomicInteger();
        return findings.stream()
                .map(f -> new CheckResult(rule.code(), rule.code() + "#" + seq.incrementAndGet(),
                        CheckResult.Outcome.HIT, CheckResult.Certainty.SUSPECT,
                        String.format(Locale.ROOT, "confidence=%.2f", f.confidence()),
                        "疑似阈值:人工确认",
                        f.reason() + "；复核:" + f.reviewVerdict()
                                + "；处置建议：" + f.dispositionSuggestion(),
                        f.evidenceQuote()))
                .toList();
    }
}
