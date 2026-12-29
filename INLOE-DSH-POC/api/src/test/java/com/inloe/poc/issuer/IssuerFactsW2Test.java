package com.inloe.poc.issuer;

import com.inloe.poc.issuer.facts.DocumentFactExtractor;
import com.inloe.poc.issuer.facts.DocumentFacts;
import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 字段抽取 W2 补齐测试：大写金额 / 前附表优先 / 开标公示 / 门槛 / 付款比例 /
 * 工期账期 / 大小写不一致降置信。7 份构造样本，main harness，断言失败退出码非 0。
 * 样本为构造文本，非真实采购文件；真实文件回测在 P1-4。
 */
public final class IssuerFactsW2Test {

    private static int failures = 0;

    /** 样本D：前附表表格优先（正文预算4500万 vs 表格限价4000万，取表格0.95）+全字段。 */
    static final String SAMPLE_D = """
            第一章 招标公告
            项目预算金额为4500万元。
            第二章 投标人须知
            投标人须知前附表
            | 条款 | 内容 |
            | 最高限价 | 4000万元 |
            | 投标保证金 | 60万元 |
            | 开标时间 | 2026年4月10日09时30分 |
            第三章 评标办法
            投标人注册资本不低于1000万元，近三年年均营业收入不低于5000万元。
            付款方式：预付款30%，验收款60%，质保金10%，验收后90天内付款。
            工期为180日历天。中标候选人公示期为2026年4月15日至2026年4月20日，公示期不少于3日。
            """;

    /** 样本E：仅中文大写金额（正文，置信0.85）。 */
    static final String SAMPLE_E = """
            最高限价为人民币捌佰万元整。投标保证金为人民币捌万元整。
            投标人注册资本不低于壹仟贰佰万元。
            """;

    /** 样本F：预算大小写一致；保证金小写80万≠大写捌拾伍万，取大写+降置信0.50+标记。 */
    static final String SAMPLE_F = """
            项目预算500万元（大写：伍佰万元整）。
            投标保证金为80万元（大写：捌拾伍万元整）。
            """;

    /** 样本G：工期月折天、付款百分之中文、账期关键词、公示天数中文。 */
    static final String SAMPLE_G = """
            工期为6个月。预付款为合同价款的百分之三十，质保金为百分之五。
            付款期限为60天。结果公示期不少于三日。
            """;

    /** 样本H：前附表章节（无表格线）优先于正文；仅开标时间→截止日派生。 */
    static final String SAMPLE_H = """
            投标人须知前附表
            最高限价：3000万元
            投标保证金：45万元
            第三章 合同条款
            最高限价为3200万元。开标时间为2026年6月1日。
            """;

    /** 样本I：亿级大写 + 万节内零位（壹拾万零伍仟）。 */
    static final String SAMPLE_I = """
            最高限价为壹亿贰仟万元整。投标保证金为壹拾万零伍仟元整。
            """;

    /** 样本J：大写角分。 */
    static final String SAMPLE_J = "投标保证金为捌万元伍角整。";

    public static void main(String[] args) {
        DocumentFactExtractor extractor = new DocumentFactExtractor();
        DocumentFacts d = extractor.extract(SAMPLE_D);
        DocumentFacts e = extractor.extract(SAMPLE_E);
        DocumentFacts f = extractor.extract(SAMPLE_F);
        DocumentFacts g = extractor.extract(SAMPLE_G);
        DocumentFacts h = extractor.extract(SAMPLE_H);
        DocumentFacts i = extractor.extract(SAMPLE_I);
        DocumentFacts j = extractor.extract(SAMPLE_J);
        print("样本D（前附表优先+全字段）", d);
        print("样本E（仅大写）", e);
        print("样本F（大小写不一致）", f);
        print("样本G（折算/中文比例）", g);
        print("样本H（前附表章节/开标派生）", h);
        print("样本I（亿级大写）", i);
        print("样本J（角分）", j);

        // D：表格优先 + 置信分级
        checkNum("D budget取表格4000万", d.budgetAmount().orElse(null), "40000000");
        checkConf("D budget conf=0.95", d, DocumentFacts.BUDGET_AMOUNT, 0.95);
        checkNum("D guaranteeAmount", d.guaranteeAmount().orElse(null), "600000");
        checkNum("D guaranteeRatio派生", d.guaranteeRatio().orElse(null), "0.015");
        checkDate("D openBid", d.openBidDate().orElse(null), LocalDate.of(2026, 4, 10));
        checkDate("D deadline开标派生", d.bidDeadline().orElse(null), LocalDate.of(2026, 4, 10));
        checkConf("D deadline conf=0.70", d, DocumentFacts.BID_DEADLINE, 0.70);
        checkNum("D registeredCapitalMin", d.registeredCapitalMin().orElse(null), "10000000");
        checkNum("D revenueMin", d.revenueMin().orElse(null), "50000000");
        checkNum("D 预付款比例", d.paymentRatios().get("预付款"), "0.30");
        checkNum("D 验收款比例", d.paymentRatios().get("验收款"), "0.60");
        checkNum("D 质保金比例", d.paymentRatios().get("质保金"), "0.10");
        checkNum("D paymentTermDays账期", d.paymentTermDays().orElse(null), "90");
        checkNum("D projectDurationDays工期", d.projectDurationDays().orElse(null), "180");
        checkDate("D publicityStart", d.publicityStartDate().orElse(null), LocalDate.of(2026, 4, 15));
        checkDate("D publicityEnd", d.publicityEndDate().orElse(null), LocalDate.of(2026, 4, 20));
        checkNum("D publicityDays", d.publicityDays().orElse(null), "3");

        // E：仅大写
        checkNum("E budget捌佰万", e.budgetAmount().orElse(null), "8000000");
        checkConf("E budget conf=0.85", e, DocumentFacts.BUDGET_AMOUNT, 0.85);
        checkNum("E guarantee捌万", e.guaranteeAmount().orElse(null), "80000");
        checkNum("E capital壹仟贰佰万", e.registeredCapitalMin().orElse(null), "12000000");
        checkNum("E guaranteeRatio派生1%", e.guaranteeRatio().orElse(null), "0.01");

        // F：大小写一致/不一致
        checkNum("F budget", f.budgetAmount().orElse(null), "5000000");
        checkConf("F budget conf=0.90", f, DocumentFacts.BUDGET_AMOUNT, 0.90);
        check("F budget无不一致标记", !f.hasCaseMismatch(DocumentFacts.BUDGET_AMOUNT));
        checkNum("F guarantee取大写85万", f.guaranteeAmount().orElse(null), "850000");
        checkConf("F guarantee conf=0.50", f, DocumentFacts.GUARANTEE_AMOUNT, 0.50);
        check("F guarantee不一致标记", f.hasCaseMismatch(DocumentFacts.GUARANTEE_AMOUNT));

        // G：折算与中文
        checkNum("G 工期6个月折180天", g.projectDurationDays().orElse(null), "180");
        checkConf("G 工期折算conf=0.75", g, DocumentFacts.PROJECT_DURATION_DAYS, 0.75);
        checkNum("G 预付款百分之三十", g.paymentRatios().get("预付款"), "0.30");
        checkNum("G 质保金百分之五", g.paymentRatios().get("质保金"), "0.05");
        checkNum("G paymentTermDays", g.paymentTermDays().orElse(null), "60");
        checkNum("G publicityDays三日", g.publicityDays().orElse(null), "3");
        check("G 无公示日期不猜", g.publicityStartDate().isEmpty());

        // H：前附表章节优先
        checkNum("H budget取前附表3000万", h.budgetAmount().orElse(null), "30000000");
        checkConf("H budget conf=0.95", h, DocumentFacts.BUDGET_AMOUNT, 0.95);
        checkNum("H guarantee", h.guaranteeAmount().orElse(null), "450000");
        checkDate("H openBid", h.openBidDate().orElse(null), LocalDate.of(2026, 6, 1));
        checkDate("H deadline派生", h.bidDeadline().orElse(null), LocalDate.of(2026, 6, 1));

        // I/J：大写解析深度
        checkNum("I budget壹亿贰仟万", i.budgetAmount().orElse(null), "120000000");
        checkNum("I guarantee壹拾万零伍仟", i.guaranteeAmount().orElse(null), "105000");
        checkNum("J guarantee捌万元伍角", j.guaranteeAmount().orElse(null), "80000.5");

        // 空文本不猜（回归）
        check("empty 无事实", extractor.extract("本文件无关键字段。").all().isEmpty());

        if (failures > 0) {
            System.out.println("W2 FAILED: " + failures + " 项断言失败");
            System.exit(1);
        }
        System.out.println("W2 OK: 全部断言通过");
    }

    private static void print(String title, DocumentFacts facts) {
        System.out.println("== " + title + " ==");
        facts.all().values().stream()
                .sorted((x, y) -> x.fieldName().compareTo(y.fieldName()))
                .forEach(f -> System.out.printf("  %-28s %-14s conf=%.2f [%s] %s%n",
                        f.fieldName(), f.valueText(), f.confidence(), f.sourceKind(), f.evidenceQuote()));
        System.out.println();
    }

    private static void check(String name, boolean ok) {
        if (!ok) {
            failures++;
            System.out.println("FAIL " + name);
        }
    }

    private static void checkNum(String name, BigDecimal actual, String expected) {
        boolean ok = actual != null && actual.compareTo(new BigDecimal(expected)) == 0;
        if (!ok) {
            failures++;
            System.out.println("FAIL " + name + " expected=" + expected + " actual=" + actual);
        }
    }

    private static void checkDate(String name, LocalDate actual, LocalDate expected) {
        if (!expected.equals(actual)) {
            failures++;
            System.out.println("FAIL " + name + " expected=" + expected + " actual=" + actual);
        }
    }

    private static void checkConf(String name, DocumentFacts facts, String field, double expected) {
        double actual = facts.get(field).map(v -> v.confidence()).orElse(-1.0);
        if (Math.abs(actual - expected) > 1e-9) {
            failures++;
            System.out.println("FAIL " + name + " expected=" + expected + " actual=" + actual);
        }
    }
}
