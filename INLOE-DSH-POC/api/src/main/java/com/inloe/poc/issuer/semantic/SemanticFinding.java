package com.inloe.poc.issuer.semantic;

/**
 * 单条语义疑似。B 类只报疑似、绝不定性：处置建议固定为人工确认口径，
 * 即使模型给出更强的处置措辞，也在构造时收敛为疑似待人工确认。
 */
public record SemanticFinding(
        String ruleCode,
        String evidenceQuote,
        String reason,
        double confidence,
        String dispositionSuggestion,
        String reviewVerdict,
        double reviewConfidence) {

    public SemanticFinding(String ruleCode, String evidenceQuote, String reason,
            double confidence, String dispositionSuggestion) {
        this(ruleCode, evidenceQuote, reason, confidence, dispositionSuggestion,
                "not_reviewed", -1);
    }

    public static final String DEFAULT_DISPOSITION = "疑似待人工确认：请人工核对原文与采购背景后再定性，不得直接作为违规结论";

    public SemanticFinding {
        if (ruleCode == null || ruleCode.isBlank()
                || evidenceQuote == null || evidenceQuote.isBlank()
                || reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("ruleCode/evidenceQuote/reason 不能为空（无证据不报）");
        }
        ruleCode = ruleCode.trim();
        evidenceQuote = evidenceQuote.trim();
        reason = reason.trim();
        if (Double.isNaN(confidence) || confidence < 0.0 || confidence > 1.0) {
            throw new IllegalArgumentException("confidence 须在 [0,1] 内: " + confidence);
        }
        // 绝不定性：处置一律收敛为疑似待人工确认，不透传模型给出的定性处置。
        dispositionSuggestion = DEFAULT_DISPOSITION;
        reviewVerdict = (reviewVerdict == null || reviewVerdict.isBlank())
                ? "not_reviewed" : reviewVerdict.trim();
    }

    /** 双模型复核后副本：一致保留/提升置信，不一致降置信并标人工确认。 */
    public SemanticFinding withReview(boolean agree, double reviewerConfidence) {
        double rc = Math.max(0, Math.min(1, reviewerConfidence));
        double eff = agree ? Math.max(confidence, (confidence + rc) / 2)
                : Math.min(confidence, rc) * 0.5;
        return new SemanticFinding(ruleCode, evidenceQuote,
                reason + (agree ? "；双模型复核一致" : "；双模型复核不一致，降级人工确认"),
                eff, dispositionSuggestion, agree ? "agree" : "disagree", rc);
    }

    public SemanticFinding withReviewFailed() {
        return new SemanticFinding(ruleCode, evidenceQuote,
                reason + "；双模型复核未完成，降级人工确认",
                confidence * 0.7, dispositionSuggestion, "review_failed", -1);
    }
}
