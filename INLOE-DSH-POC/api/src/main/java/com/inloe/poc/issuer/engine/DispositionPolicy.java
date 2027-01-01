package com.inloe.poc.issuer.engine;

import com.inloe.poc.issuer.engine.CheckResult.Certainty;
import com.inloe.poc.issuer.engine.RuleCheckpoint.ThresholdKind;

/**
 * 处置分级二维映射（dev-plan §1.2 建议稿，待产品确认）：
 * 原风险等级 × 判定确定性。B/C 致命项降一档呈现，确认采纳后升回原档；
 * 经验阈值命中处置不超过「发布前必改」，经验值不进阻断档。
 */
public final class DispositionPolicy {

    public enum Disposition {
        BLOCKER("阻断发布（提示）"),
        MUST_FIX("发布前必改"),
        FIX_ADVICE("提示整改"),
        OPTIMIZE("建议优化");

        private final String label;

        Disposition(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    private DispositionPolicy() {
    }

    public static Disposition map(String riskLevel, Certainty certainty, ThresholdKind thresholdKind) {
        Disposition d = switch (riskLevel == null ? "" : riskLevel) {
            case "fatal" -> switch (certainty) {
                case HARD -> Disposition.BLOCKER;
                case SUSPECT -> Disposition.MUST_FIX;
                case WARNING -> Disposition.FIX_ADVICE;
            };
            case "serious" -> certainty == Certainty.HARD ? Disposition.MUST_FIX : Disposition.FIX_ADVICE;
            case "general" -> certainty == Certainty.HARD ? Disposition.FIX_ADVICE : Disposition.OPTIMIZE;
            default -> Disposition.OPTIMIZE;
        };
        if (thresholdKind == ThresholdKind.EXPERIENCE && d == Disposition.BLOCKER) {
            return Disposition.MUST_FIX;
        }
        return d;
    }
}
