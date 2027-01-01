package com.inloe.poc.issuer.engine;

/**
 * 单判定点执行结果，归一为 hit/pass/na/unjudged（+确定性 hard/suspect/warning）。
 * hit 落 bid_finding，其余落 issuer_rule_result（轨迹完整性）。
 */
public record CheckResult(
        String ruleId,
        String checkpointId,
        Outcome outcome,
        Certainty certainty,
        String measuredValue,
        String thresholdValue,
        String message,
        String evidenceQuote) {

    public enum Outcome {
        HIT, PASS, NA, UNJUDGED, SKIPPED
    }

    public enum Certainty {
        HARD, SUSPECT, WARNING
    }

    public static CheckResult hit(RuleCheckpoint cp, Certainty certainty,
            String measured, String threshold, String message, String evidence) {
        return new CheckResult(cp.ruleId(), cp.checkpointId(), Outcome.HIT,
                certainty, measured, threshold, message, evidence);
    }

    public static CheckResult pass(RuleCheckpoint cp, String measured, String threshold, String message) {
        return new CheckResult(cp.ruleId(), cp.checkpointId(), Outcome.PASS,
                Certainty.HARD, measured, threshold, message, null);
    }

    public static CheckResult unjudged(RuleCheckpoint cp, String reason) {
        return new CheckResult(cp.ruleId(), cp.checkpointId(), Outcome.UNJUDGED,
                Certainty.SUSPECT, null, null, reason, null);
    }
}
