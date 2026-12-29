package com.inloe.poc.issuer.engine;

import com.inloe.poc.issuer.engine.CheckResult.Certainty;
import com.inloe.poc.issuer.facts.DocumentFacts;
import com.inloe.poc.issuer.facts.FactValue;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * numeric 数值阈值执行器，四种形态（params 决定）：
 * 1. 复合上限：ratioField/maxRatio、amountField/maxAmount（保证金 ≤2% 且 ≤80万），至少配一组。
 * 2. 单值上下限：valueField + maxValue/minValue（质保金比例、账期、审计年限、标志位 0/1 等），
 *    unitLabel 展示单位、percentValue=true 时按百分比展示。
 * 3. 占基准比例：numeratorField/denominatorField + maxRatioToBase/minRatioToBase
 *    （注册资本/营收/业绩要求占预算比例）；warnMinRatioToBase/warnMaxRatioToBase 为经验
 *    预警带（带外命中 WARNING，如最高限价下浮偏离惯例区间），硬上限仍由 maxRatioToBase 管。
 * 双层取严在此类实现：params 载入的已是取严后阈值（规则发布时计算）。
 * 字段缺失记 UNJUDGED，不猜。
 */
public final class NumericExecutor implements CheckpointExecutor {

    @Override
    public RuleCheckpoint.ExecutorType type() {
        return RuleCheckpoint.ExecutorType.NUMERIC;
    }

    @Override
    public CheckResult execute(RuleCheckpoint cp, DocumentFacts facts) {
        if (cp.stringParam("numeratorField", null) != null) {
            return ratioToBase(cp, facts);
        }
        if (cp.stringParam("valueField", null) != null) {
            return singleValue(cp, facts);
        }
        return compositeCap(cp, facts);
    }

    private CheckResult singleValue(RuleCheckpoint cp, DocumentFacts facts) {
        String field = cp.stringParam("valueField", null);
        BigDecimal max = cp.decimalParam("maxValue");
        BigDecimal min = cp.decimalParam("minValue");
        if (max == null && min == null) {
            return CheckResult.unjudged(cp, "判定点参数未配置（maxValue/minValue 均缺失）");
        }
        Optional<FactValue> fact = facts.get(field).filter(f -> f.valueNum() != null);
        if (fact.isEmpty()) {
            return CheckResult.unjudged(cp, "字段缺失：" + field + " 未抽取");
        }
        BigDecimal v = fact.get().valueNum();
        boolean percent = cp.booleanParam("percentValue", false);
        String unit = cp.stringParam("unitLabel", "");
        String measured = display(v, percent) + unit;
        List<String> thresholds = new ArrayList<>();
        if (max != null) {
            thresholds.add("≤" + display(max, percent) + unit);
        }
        if (min != null) {
            thresholds.add("≥" + display(min, percent) + unit);
        }
        String threshold = String.join(" 且 ", thresholds);
        if ((max != null && v.compareTo(max) > 0) || (min != null && v.compareTo(min) < 0)) {
            return CheckResult.hit(cp, certaintyOf(fact.get()), measured, threshold,
                    cp.ruleName() + "：实测 " + measured + "，要求 " + threshold,
                    fact.get().evidenceQuote());
        }
        return CheckResult.pass(cp, measured, threshold, cp.ruleName() + "：满足阈值");
    }

    private CheckResult ratioToBase(RuleCheckpoint cp, DocumentFacts facts) {
        String numeratorField = cp.stringParam("numeratorField", null);
        String denominatorField = cp.stringParam("denominatorField", DocumentFacts.BUDGET_AMOUNT);
        BigDecimal maxRatio = cp.decimalParam("maxRatioToBase");
        BigDecimal minRatio = cp.decimalParam("minRatioToBase");
        BigDecimal warnMin = cp.decimalParam("warnMinRatioToBase");
        BigDecimal warnMax = cp.decimalParam("warnMaxRatioToBase");
        if (maxRatio == null && minRatio == null && warnMin == null && warnMax == null) {
            return CheckResult.unjudged(cp, "判定点参数未配置（占基准比例阈值缺失）");
        }
        Optional<FactValue> numerator = facts.get(numeratorField).filter(f -> f.valueNum() != null);
        Optional<FactValue> denominator = facts.get(denominatorField).filter(f -> f.valueNum() != null);
        if (numerator.isEmpty() || denominator.isEmpty()) {
            return CheckResult.unjudged(cp, "字段缺失："
                    + (numerator.isEmpty() ? numeratorField : denominatorField) + " 未抽取");
        }
        if (denominator.get().valueNum().signum() <= 0) {
            return CheckResult.unjudged(cp, "字段不可判：" + denominatorField + " 非正数");
        }
        BigDecimal ratio = numerator.get().valueNum()
                .divide(denominator.get().valueNum(), 6, RoundingMode.HALF_UP);
        String measured = "占基准 " + percent(ratio) + "（"
                + numerator.get().valueNum().toPlainString() + "÷"
                + denominator.get().valueNum().toPlainString() + "）";
        List<String> thresholds = new ArrayList<>();
        if (minRatio != null) {
            thresholds.add("≥" + percent(minRatio));
        }
        if (maxRatio != null) {
            thresholds.add("≤" + percent(maxRatio));
        }
        if (warnMin != null || warnMax != null) {
            thresholds.add("经验带 " + (warnMin == null ? "" : percent(warnMin))
                    + "~" + (warnMax == null ? "" : percent(warnMax)));
        }
        String threshold = String.join(" 且 ", thresholds);
        String evidence = numerator.get().evidenceQuote() + "；" + denominator.get().evidenceQuote();

        if ((maxRatio != null && ratio.compareTo(maxRatio) > 0)
                || (minRatio != null && ratio.compareTo(minRatio) < 0)) {
            return CheckResult.hit(cp, certaintyOf(numerator.get(), denominator.get()),
                    measured, threshold,
                    cp.ruleName() + "：实测" + measured + "，要求 " + threshold, evidence);
        }
        if ((warnMin != null && ratio.compareTo(warnMin) < 0)
                || (warnMax != null && ratio.compareTo(warnMax) > 0)) {
            return CheckResult.hit(cp, Certainty.WARNING, measured, threshold,
                    cp.ruleName() + "：实测" + measured + "，偏离经验预警带（仅提示）", evidence);
        }
        return CheckResult.pass(cp, measured, threshold, cp.ruleName() + "：比例满足要求");
    }

    private CheckResult compositeCap(RuleCheckpoint cp, DocumentFacts facts) {
        String ratioField = cp.stringParam("ratioField", null);
        String amountField = cp.stringParam("amountField", null);
        BigDecimal maxRatio = cp.decimalParam("maxRatio");
        BigDecimal maxAmount = cp.decimalParam("maxAmount");

        Optional<FactValue> ratio = ratioField == null ? Optional.empty() : facts.get(ratioField);
        Optional<FactValue> amount = amountField == null ? Optional.empty() : facts.get(amountField);

        boolean ratioConfigured = ratioField != null && maxRatio != null;
        boolean amountConfigured = amountField != null && maxAmount != null;
        if (!ratioConfigured && !amountConfigured) {
            return CheckResult.unjudged(cp, "判定点参数未配置（ratio/amount 上限均缺失）");
        }
        boolean ratioUsable = ratioConfigured && ratio.isPresent() && ratio.get().valueNum() != null;
        boolean amountUsable = amountConfigured && amount.isPresent() && amount.get().valueNum() != null;
        if (!ratioUsable && !amountUsable) {
            return CheckResult.unjudged(cp, "字段缺失：保证金比例与金额均未抽取");
        }

        List<String> violations = new ArrayList<>();
        List<String> measured = new ArrayList<>();
        List<String> thresholds = new ArrayList<>();
        StringBuilder evidence = new StringBuilder();

        if (ratioUsable) {
            BigDecimal v = ratio.get().valueNum();
            measured.add("比例=" + percent(v));
            thresholds.add("≤" + percent(maxRatio));
            if (v.compareTo(maxRatio) > 0) {
                violations.add("比例 " + percent(v) + " 超过上限 " + percent(maxRatio));
            }
            evidence.append(ratio.get().evidenceQuote());
        }
        if (amountUsable) {
            BigDecimal v = amount.get().valueNum();
            measured.add("金额=" + v.toPlainString() + "元");
            thresholds.add("≤" + maxAmount.toPlainString() + "元");
            if (v.compareTo(maxAmount) > 0) {
                violations.add("金额 " + v.toPlainString() + "元超过上限 " + maxAmount.toPlainString() + "元");
            }
            if (evidence.length() > 0) {
                evidence.append("；");
            }
            evidence.append(amount.get().evidenceQuote());
        }

        String measuredText = String.join("，", measured);
        String thresholdText = String.join(" 且 ", thresholds);
        if (!violations.isEmpty()) {
            return CheckResult.hit(cp,
                    certaintyOf(ratio.orElse(null), amount.orElse(null)),
                    measuredText, thresholdText,
                    cp.ruleName() + "：" + String.join("；", violations),
                    evidence.toString());
        }
        return CheckResult.pass(cp, measuredText, thresholdText, cp.ruleName() + "：未超过上限");
    }

    private static String display(BigDecimal v, boolean percent) {
        return percent ? percent(v) : v.stripTrailingZeros().toPlainString();
    }

    private static String percent(BigDecimal ratio) {
        return ratio.movePointRight(2).stripTrailingZeros().toPlainString() + "%";
    }
}
