package com.inloe.poc.issuer.engine;

import com.inloe.poc.issuer.engine.CheckResult.Certainty;
import com.inloe.poc.issuer.facts.DocumentFacts;
import com.inloe.poc.issuer.facts.FactValue;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;

/**
 * cross_field 跨字段一致性执行器（标注表 A 类 cross_field 型）。
 * params mode：
 * - set_intersection：leftField/rightField 为项集文本（顿号/逗号/分号/换行分隔），
 *   交集非空命中；同项匹配需语义消歧，命中默认 SUSPECT（forceHard 可改）。
 * - datetime_equality：leftField/rightField 为时刻文本（ISO 或 yyyy-MM-dd HH:mm），
 *   不相等命中；一侧只有日期时按日期比。
 * 任一字段缺失记 UNJUDGED，不硬判。
 */
public final class CrossFieldExecutor implements CheckpointExecutor {

    @Override
    public RuleCheckpoint.ExecutorType type() {
        return RuleCheckpoint.ExecutorType.CROSS_FIELD;
    }

    @Override
    public CheckResult execute(RuleCheckpoint cp, DocumentFacts facts) {
        String mode = cp.stringParam("mode", null);
        String leftField = cp.stringParam("leftField", null);
        String rightField = cp.stringParam("rightField", null);
        if (mode == null || leftField == null || rightField == null) {
            return CheckResult.unjudged(cp, "判定点参数未配置（mode/leftField/rightField 缺失）");
        }
        Optional<FactValue> left = TextSupport.textFact(facts, leftField);
        Optional<FactValue> right = TextSupport.textFact(facts, rightField);
        if (left.isEmpty() || right.isEmpty()) {
            return CheckResult.unjudged(cp, "字段缺失："
                    + (left.isEmpty() ? leftField : rightField) + " 未抽取");
        }
        return switch (mode) {
            case "set_intersection" -> setIntersection(cp, left.get(), right.get());
            case "datetime_equality" -> datetimeEquality(cp, left.get(), right.get());
            default -> CheckResult.unjudged(cp, "判定点参数未配置（未知 mode：" + mode + "）");
        };
    }

    private CheckResult setIntersection(RuleCheckpoint cp, FactValue left, FactValue right) {
        Set<String> leftItems = itemSet(left.valueText());
        Set<String> rightItems = itemSet(right.valueText());
        Set<String> intersection = new LinkedHashSet<>(leftItems);
        intersection.retainAll(rightItems);
        String threshold = "两项集交集为空";
        if (!intersection.isEmpty()) {
            Certainty certainty = cp.booleanParam("forceHard", false)
                    ? certaintyOf(left, right) : Certainty.SUSPECT;
            return CheckResult.hit(cp, certainty,
                    "交集=" + intersection, threshold,
                    cp.ruleName() + "：同一事项既在资格条件又在评分加分 " + intersection
                            + "（同项认定待人工消歧）",
                    TextSupport.quote(left.evidenceQuote() == null ? left.valueText() : left.evidenceQuote())
                            + "；"
                            + TextSupport.quote(right.evidenceQuote() == null ? right.valueText() : right.evidenceQuote()));
        }
        return CheckResult.pass(cp, "交集为空（左" + leftItems.size() + "项/右" + rightItems.size() + "项）",
                threshold, cp.ruleName() + "：资格项与评分项无重叠");
    }

    private CheckResult datetimeEquality(RuleCheckpoint cp, FactValue left, FactValue right) {
        LocalDateTime leftTime = parseDateTime(left.valueText());
        LocalDateTime rightTime = parseDateTime(right.valueText());
        if (leftTime == null || rightTime == null) {
            return CheckResult.unjudged(cp, "字段不可解析：时刻文本格式不识别（"
                    + left.valueText() + " / " + right.valueText() + "）");
        }
        String threshold = "两时刻相等";
        String measured = leftTime + " vs " + rightTime;
        if (!leftTime.equals(rightTime)) {
            return CheckResult.hit(cp, certaintyOf(left, right), measured, threshold,
                    cp.ruleName() + "：投标截止与开标非同日同时（" + measured + "）",
                    TextSupport.quote(left.evidenceQuote() == null ? left.valueText() : left.evidenceQuote())
                            + "；"
                            + TextSupport.quote(right.evidenceQuote() == null ? right.valueText() : right.evidenceQuote()));
        }
        return CheckResult.pass(cp, measured, threshold, cp.ruleName() + "：截止与开标同日同时");
    }

    static Set<String> itemSet(String text) {
        Set<String> items = new LinkedHashSet<>();
        for (String part : text.split("[、,，;；\\n]+")) {
            String item = part.trim().replaceAll("\\s+", "");
            if (!item.isEmpty()) {
                items.add(item);
            }
        }
        return items;
    }

    static LocalDateTime parseDateTime(String text) {
        String t = text.trim().replace(' ', 'T');
        try {
            return LocalDateTime.parse(t);
        } catch (DateTimeParseException ignored) {
            try {
                return LocalDate.parse(t).atStartOfDay();
            } catch (DateTimeParseException ignored2) {
                return null;
            }
        }
    }
}
