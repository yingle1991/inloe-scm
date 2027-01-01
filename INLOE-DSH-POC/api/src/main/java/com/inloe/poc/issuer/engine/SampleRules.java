package com.inloe.poc.issuer.engine;

import com.inloe.poc.issuer.facts.DocumentFacts;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * W1 三条样板规则（口径最无争议的三条，dev-plan §7 W1④）：
 * 1.6.1 保证金 numeric、1.5.1 等标期 date_interval、3.2 评分总分 score_arith。
 * 正式规则库由 113 条导入工具（W2）生成，本类仅作框架端到端验证与回归样本锚点。
 */
public final class SampleRules {

    private SampleRules() {
    }

    public static List<RuleCheckpoint> checkpoints() {
        return List.of(guarantee(), bidPeriod(), scoreTotal());
    }

    /** 1.6.1 投标保证金 ≤2% 且 ≤80万（法规红线）。 */
    public static RuleCheckpoint guarantee() {
        return new RuleCheckpoint("1.6.1#1", "1.6.1", "投标保证金比例与金额上限",
                "fatal", RuleCheckpoint.ExecutorType.NUMERIC, RuleCheckpoint.ThresholdKind.LEGAL,
                Map.of(
                        "ratioField", DocumentFacts.GUARANTEE_RATIO,
                        "maxRatio", new BigDecimal("0.02"),
                        "amountField", DocumentFacts.GUARANTEE_AMOUNT,
                        "maxAmount", new BigDecimal("800000")));
    }

    /** 1.5.1 等标期（文件发售/公告发布至投标截止）≥20 日（法规红线）。 */
    public static RuleCheckpoint bidPeriod() {
        return new RuleCheckpoint("1.5.1#1", "1.5.1", "等标期不少于20日",
                "fatal", RuleCheckpoint.ExecutorType.DATE_INTERVAL, RuleCheckpoint.ThresholdKind.LEGAL,
                Map.of(
                        "startField", DocumentFacts.PUBLISH_DATE,
                        "endField", DocumentFacts.BID_DEADLINE,
                        "statedDaysField", DocumentFacts.STATED_BID_DAYS,
                        "minDays", new BigDecimal("20")));
    }

    /** 3.2 评标总分 =100（逻辑一致性）。 */
    public static RuleCheckpoint scoreTotal() {
        return new RuleCheckpoint("3.2#1", "3.2", "评标总分等于100",
                "serious", RuleCheckpoint.ExecutorType.SCORE_ARITH, RuleCheckpoint.ThresholdKind.LEGAL,
                Map.of(
                        "totalField", DocumentFacts.SCORE_TOTAL,
                        "expectedTotal", new BigDecimal("100")));
    }
}
