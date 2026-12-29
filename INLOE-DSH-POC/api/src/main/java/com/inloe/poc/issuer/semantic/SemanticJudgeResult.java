package com.inloe.poc.issuer.semantic;

import com.inloe.poc.issuer.engine.CheckResult;
import java.util.List;
import java.util.Locale;

/**
 * 单条 B 类规则的语义判定结果，与 engine/CheckResult 对齐：
 * 有疑似 → HIT + SUSPECT（绝不 HARD 定性）；已判定无疑似 → PASS + SUSPECT
 * （语义未发现不等于合规定性）；未启用/未接入/调用失败 → UNJUDGED + SUSPECT。
 */
public record SemanticJudgeResult(
        Status status,
        SemanticRule rule,
        List<SemanticFinding> findings,
        String message,
        String source) {

    public enum Status {
        JUDGED, UNJUDGED
    }

    public SemanticJudgeResult {
        findings = findings == null ? List.of() : List.copyOf(findings);
        if (status == Status.UNJUDGED && !findings.isEmpty()) {
            throw new IllegalArgumentException("未判定状态不得携带疑似列表");
        }
    }

    public static SemanticJudgeResult judged(SemanticRule rule, List<SemanticFinding> findings,
            String source) {
        String msg = findings == null || findings.isEmpty()
                ? "语义判定未发现疑似（仅表示本片段未检出，不作合规定性）"
                : "语义判定发现 " + findings.size() + " 条疑似，待人工确认";
        return new SemanticJudgeResult(Status.JUDGED, rule, findings, msg, source);
    }

    public static SemanticJudgeResult unjudged(SemanticRule rule, String reason, String source) {
        return new SemanticJudgeResult(Status.UNJUDGED, rule, List.of(), reason, source);
    }

    /** 归一为现有引擎结果结构，供后续接入 RuleEngine/落库时复用。 */
    public List<CheckResult> toCheckResults() {
        String checkpointId = rule.code() + "#1";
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
                        f.reason() + "；处置建议：" + f.dispositionSuggestion(),
                        f.evidenceQuote()))
                .toList();
    }
}
