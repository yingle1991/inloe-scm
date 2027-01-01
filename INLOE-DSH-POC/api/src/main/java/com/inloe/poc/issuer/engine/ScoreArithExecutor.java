package com.inloe.poc.issuer.engine;

import com.inloe.poc.issuer.engine.CheckResult.Certainty;
import com.inloe.poc.issuer.facts.DocumentFacts;
import com.inloe.poc.issuer.facts.FactValue;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * score_arith 分值算术执行器，params mode 决定形态：
 * - total（默认）：评标总分 =expectedTotal（默认100），显式总分与大项合计双路校验。
 * - weights：weight_item: 前缀各权重和 =100%（小数或百分数形态自动识别）。
 * - subitems：score_subitem: 前缀子项和 = expectedField 该项满分。
 * - deduction_cap：deductionField 单次扣分上限 ≤ fullScoreField 该项满分。
 * - subjective_ratio：subjectiveField 主观分占比 > maxRatio 且全文无量化细则表述才命中
 *   （细则有无需语义辅助，命中 SUSPECT；占比超限但文本缺失记 UNJUDGED）。
 * 大项含子项防重复计靠抽取口径（只抽大项）+回归样本守。字段缺失记 UNJUDGED。
 */
public final class ScoreArithExecutor implements CheckpointExecutor {

    @Override
    public RuleCheckpoint.ExecutorType type() {
        return RuleCheckpoint.ExecutorType.SCORE_ARITH;
    }

    @Override
    public CheckResult execute(RuleCheckpoint cp, DocumentFacts facts) {
        return switch (cp.stringParam("mode", "total")) {
            case "weights" -> weights(cp, facts);
            case "subitems" -> subitems(cp, facts);
            case "deduction_cap" -> deductionCap(cp, facts);
            case "subjective_ratio" -> subjectiveRatio(cp, facts);
            default -> total(cp, facts);
        };
    }

    private CheckResult total(RuleCheckpoint cp, DocumentFacts facts) {
        BigDecimal expected = cp.decimalParam("expectedTotal");
        if (expected == null) {
            expected = new BigDecimal("100");
        }
        String threshold = "=" + expected.toPlainString() + "分";

        Optional<FactValue> total = facts.get(cp.stringParam("totalField", DocumentFacts.SCORE_TOTAL));
        Map<String, BigDecimal> items = facts.scoreItems();
        if (total.isEmpty() && items.isEmpty()) {
            return CheckResult.unjudged(cp, "字段缺失：评分总分与大项分值均未抽取");
        }

        StringBuilder measured = new StringBuilder();
        StringBuilder problems = new StringBuilder();
        String evidence = null;

        if (total.isPresent() && total.get().valueNum() != null) {
            BigDecimal v = total.get().valueNum();
            measured.append("总分=").append(v.toPlainString());
            evidence = total.get().evidenceQuote();
            if (v.compareTo(expected) != 0) {
                problems.append("总分 ").append(v.toPlainString())
                        .append(" ≠ ").append(expected.toPlainString());
            }
        }
        if (!items.isEmpty()) {
            BigDecimal sum = items.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
            if (measured.length() > 0) {
                measured.append("，");
            }
            measured.append("大项合计=").append(sum.toPlainString()).append(items);
            if (sum.compareTo(expected) != 0) {
                if (problems.length() > 0) {
                    problems.append("；");
                }
                problems.append("大项合计 ").append(sum.toPlainString())
                        .append(" ≠ ").append(expected.toPlainString());
            }
        }

        if (problems.length() > 0) {
            return CheckResult.hit(cp, certaintyOf(total.orElse(null)),
                    measured.toString(), threshold,
                    cp.ruleName() + "：" + problems, evidence);
        }
        return CheckResult.pass(cp, measured.toString(), threshold, cp.ruleName() + "：分值合计正确");
    }

    private CheckResult weights(RuleCheckpoint cp, DocumentFacts facts) {
        Map<String, BigDecimal> weights = prefixedNums(facts,
                cp.stringParam("itemsPrefix", FieldNames.WEIGHT_ITEM_PREFIX));
        if (weights.isEmpty()) {
            return CheckResult.unjudged(cp, "字段缺失：各评分项权重未抽取");
        }
        BigDecimal sum = weights.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        boolean percentScale = sum.compareTo(new BigDecimal("2")) > 0;
        BigDecimal expected = percentScale ? new BigDecimal("100") : BigDecimal.ONE;
        BigDecimal tolerance = percentScale ? new BigDecimal("0.5") : new BigDecimal("0.005");
        String measured = "权重和=" + sum.stripTrailingZeros().toPlainString()
                + (percentScale ? "%" : "") + weights;
        String threshold = "=100%";
        if (sum.subtract(expected).abs().compareTo(tolerance) > 0) {
            return CheckResult.hit(cp, Certainty.HARD, measured, threshold,
                    cp.ruleName() + "：权重和不等于100%", "权重抽取：" + weights);
        }
        return CheckResult.pass(cp, measured, threshold, cp.ruleName() + "：权重和为100%");
    }

    private CheckResult subitems(RuleCheckpoint cp, DocumentFacts facts) {
        Map<String, BigDecimal> subitems = prefixedNums(facts,
                cp.stringParam("itemsPrefix", FieldNames.SCORE_SUBITEM_PREFIX));
        String expectedField = cp.stringParam("expectedField", FieldNames.SCORE_ITEM_FULL_SCORE);
        Optional<FactValue> full = facts.get(expectedField).filter(f -> f.valueNum() != null);
        if (subitems.isEmpty() || full.isEmpty()) {
            return CheckResult.unjudged(cp, "字段缺失："
                    + (subitems.isEmpty() ? "子项分值" : expectedField) + " 未抽取");
        }
        BigDecimal sum = subitems.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal expected = full.get().valueNum();
        String measured = "子项和=" + sum.stripTrailingZeros().toPlainString() + subitems;
        String threshold = "=该项满分" + expected.stripTrailingZeros().toPlainString() + "分";
        if (sum.compareTo(expected) != 0) {
            return CheckResult.hit(cp, certaintyOf(full.get()), measured, threshold,
                    cp.ruleName() + "：子项和 " + sum.stripTrailingZeros().toPlainString()
                            + " ≠ 该项满分 " + expected.stripTrailingZeros().toPlainString(),
                    full.get().evidenceQuote());
        }
        return CheckResult.pass(cp, measured, threshold, cp.ruleName() + "：子项和等于该项满分");
    }

    private CheckResult deductionCap(RuleCheckpoint cp, DocumentFacts facts) {
        String deductionField = cp.stringParam("deductionField", FieldNames.DEDUCTION_MAX);
        String fullField = cp.stringParam("fullScoreField", FieldNames.DEDUCTION_ITEM_FULL_SCORE);
        Optional<FactValue> deduction = facts.get(deductionField).filter(f -> f.valueNum() != null);
        Optional<FactValue> full = facts.get(fullField).filter(f -> f.valueNum() != null);
        if (deduction.isEmpty() || full.isEmpty()) {
            return CheckResult.unjudged(cp, "字段缺失："
                    + (deduction.isEmpty() ? deductionField : fullField) + " 未抽取");
        }
        BigDecimal d = deduction.get().valueNum();
        BigDecimal f = full.get().valueNum();
        String measured = "单次扣分上限=" + d.stripTrailingZeros().toPlainString() + "分";
        String threshold = "≤该项满分" + f.stripTrailingZeros().toPlainString() + "分";
        if (d.compareTo(f) > 0) {
            return CheckResult.hit(cp, certaintyOf(deduction.get(), full.get()),
                    measured, threshold,
                    cp.ruleName() + "：单次扣分 " + d.stripTrailingZeros().toPlainString()
                            + " 分超过该项满分 " + f.stripTrailingZeros().toPlainString() + " 分",
                    deduction.get().evidenceQuote());
        }
        return CheckResult.pass(cp, measured, threshold, cp.ruleName() + "：扣分上限未超满分");
    }

    private CheckResult subjectiveRatio(RuleCheckpoint cp, DocumentFacts facts) {
        String field = cp.stringParam("subjectiveField", FieldNames.SUBJECTIVE_SCORE_RATIO);
        BigDecimal maxRatio = cp.decimalParam("maxRatio");
        if (maxRatio == null) {
            maxRatio = new BigDecimal("0.4");
        }
        Optional<FactValue> ratio = facts.get(field).filter(f -> f.valueNum() != null);
        if (ratio.isEmpty()) {
            return CheckResult.unjudged(cp, "字段缺失：" + field + " 未抽取");
        }
        BigDecimal v = ratio.get().valueNum();
        String measured = "主观分占比=" + v.movePointRight(2).stripTrailingZeros().toPlainString() + "%";
        String threshold = "≤" + maxRatio.movePointRight(2).stripTrailingZeros().toPlainString()
                + "%（或有量化细则）";
        if (v.compareTo(maxRatio) <= 0) {
            return CheckResult.pass(cp, measured, threshold, cp.ruleName() + "：主观分占比未超限");
        }
        Optional<FactValue> text = TextSupport.textFact(facts,
                cp.stringParam("textField", FieldNames.DOCUMENT_TEXT));
        if (text.isEmpty()) {
            return CheckResult.unjudged(cp, "主观分占比超限但全文未抽取，量化细则有无无法确认");
        }
        boolean hasDetail = cp.listParam("detailWords").stream()
                .anyMatch(text.get().valueText()::contains);
        if (hasDetail) {
            return CheckResult.pass(cp, measured + "（有量化细则）", threshold,
                    cp.ruleName() + "：占比超限但已设量化评分细则");
        }
        return CheckResult.hit(cp, Certainty.SUSPECT, measured, threshold,
                cp.ruleName() + "：" + measured + "且未检索到量化评分细则（疑似）",
                ratio.get().evidenceQuote());
    }

    private static Map<String, BigDecimal> prefixedNums(DocumentFacts facts, String prefix) {
        Map<String, BigDecimal> out = new LinkedHashMap<>();
        facts.all().forEach((k, v) -> {
            if (k.startsWith(prefix) && v.valueNum() != null) {
                out.put(k.substring(prefix.length()), v.valueNum());
            }
        });
        return out;
    }
}
