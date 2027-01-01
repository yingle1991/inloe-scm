package com.inloe.poc.issuer.engine;

import com.inloe.poc.issuer.engine.CheckResult.Certainty;
import com.inloe.poc.issuer.facts.DocumentFacts;
import com.inloe.poc.issuer.facts.FactValue;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Optional;

/**
 * date_interval 日期间隔执行器（如等标期 ≥20 日、签约 ≤30 日、公告不晚于获取开始 minDays=0）。
 * params：startField/endField/statedDaysField、minDays/maxDays 至少配一个、
 * statedOnly=true 只认文件声明天数（如投标有效期、约定时限）、
 * altMinDays+conditionField+strictValues 条件阈值（公示期依法≥3/非强制≥1 这类：
 * 条件字段值命中 strictValues 用 minDays，否则用 altMinDays；条件未知时
 * 满足严档 PASS、低于宽档 HIT、介于两档 UNJUDGED 不硬判）、
 * forceSuspect 命中降 suspect（如实质性修改认定需语义辅助）。
 * 实际日期差优先于文件声明天数；节假日口径参数化待法务确认，默认自然日。
 */
public final class DateIntervalExecutor implements CheckpointExecutor {

    @Override
    public RuleCheckpoint.ExecutorType type() {
        return RuleCheckpoint.ExecutorType.DATE_INTERVAL;
    }

    @Override
    public CheckResult execute(RuleCheckpoint cp, DocumentFacts facts) {
        BigDecimal minDays = cp.decimalParam("minDays");
        BigDecimal maxDays = cp.decimalParam("maxDays");
        if (minDays == null && maxDays == null) {
            return CheckResult.unjudged(cp, "判定点参数未配置（minDays/maxDays 均缺失）");
        }

        if (!cp.booleanParam("statedOnly", false)) {
            Optional<FactValue> start = facts.get(cp.stringParam("startField", DocumentFacts.PUBLISH_DATE));
            Optional<FactValue> end = facts.get(cp.stringParam("endField", DocumentFacts.BID_DEADLINE));
            if (start.isPresent() && end.isPresent()
                    && start.get().valueDate() != null && end.get().valueDate() != null) {
                LocalDate s = start.get().valueDate();
                LocalDate e = end.get().valueDate();
                long days = ChronoUnit.DAYS.between(s, e);
                return judge(cp, facts, BigDecimal.valueOf(days),
                        days + "日（" + s + " → " + e + "）",
                        certaintyOf(start.get(), end.get()),
                        start.get().evidenceQuote() + "；" + end.get().evidenceQuote());
            }
        }

        Optional<FactValue> stated = facts.get(
                cp.stringParam("statedDaysField", DocumentFacts.STATED_BID_DAYS));
        if (stated.isPresent() && stated.get().valueNum() != null) {
            BigDecimal days = stated.get().valueNum();
            return judge(cp, facts, days,
                    "声明" + days.stripTrailingZeros().toPlainString() + "日（无实际日期核对）",
                    certaintyOf(stated.get()), stated.get().evidenceQuote());
        }

        return CheckResult.unjudged(cp, "字段缺失：起止日期与声明天数均未抽取");
    }

    private CheckResult judge(RuleCheckpoint cp, DocumentFacts facts, BigDecimal days,
            String measured, Certainty certainty, String evidence) {
        BigDecimal minDays = cp.decimalParam("minDays");
        BigDecimal maxDays = cp.decimalParam("maxDays");
        BigDecimal altMinDays = cp.decimalParam("altMinDays");
        if (cp.booleanParam("forceSuspect", false)) {
            certainty = Certainty.SUSPECT;
        }

        if (minDays != null && altMinDays != null) {
            String conditionField = cp.stringParam("conditionField", null);
            Optional<FactValue> condition = conditionField == null
                    ? Optional.empty() : TextSupport.textFact(facts, conditionField);
            if (condition.isEmpty()) {
                if (days.compareTo(minDays) >= 0) {
                    return CheckResult.pass(cp, measured, "≥" + plain(minDays) + "日（严档）",
                            cp.ruleName() + "：满足严档要求");
                }
                if (days.compareTo(altMinDays) < 0) {
                    return CheckResult.hit(cp, certainty, measured,
                            "≥" + plain(altMinDays) + "日（宽档）",
                            cp.ruleName() + "：间隔 " + plain(days) + " 日，连宽档 "
                                    + plain(altMinDays) + " 日都不足", evidence);
                }
                return CheckResult.unjudged(cp, "条件字段缺失：" + conditionField
                        + " 未抽取，间隔介于宽严两档之间无法判定");
            }
            boolean strict = cp.listParam("strictValues").stream()
                    .anyMatch(v -> condition.get().valueText().contains(v));
            minDays = strict ? minDays : altMinDays;
        }

        StringBuilder threshold = new StringBuilder();
        if (minDays != null) {
            threshold.append("≥").append(plain(minDays)).append("日");
        }
        if (maxDays != null) {
            if (threshold.length() > 0) {
                threshold.append(" 且 ");
            }
            threshold.append("≤").append(plain(maxDays)).append("日");
        }
        if ((minDays != null && days.compareTo(minDays) < 0)
                || (maxDays != null && days.compareTo(maxDays) > 0)) {
            return CheckResult.hit(cp, certainty, measured, threshold.toString(),
                    cp.ruleName() + "：实际间隔 " + plain(days) + " 日，要求 " + threshold,
                    evidence);
        }
        return CheckResult.pass(cp, measured, threshold.toString(),
                cp.ruleName() + "：间隔满足要求");
    }

    private static String plain(BigDecimal v) {
        return v.stripTrailingZeros().toPlainString();
    }
}
