package com.inloe.poc.issuer;

import com.inloe.poc.issuer.facts.DocumentFactExtractor;
import com.inloe.poc.issuer.facts.DocumentFacts;
import com.inloe.poc.issuer.facts.FactValue;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/**
 * 字段抽取 spike（W1③）：3 份构造样本文本验证保证金/等标期/评分结构抽取可行性。
 * 无 JUnit 依赖的 main  harness：javac 编译后直接 java 运行，断言失败退出码非 0。
 * 样本为构造文本，非真实采购文件；真实文件回测在 P1-4。
 */
public final class IssuerFactsSpikeTest {

    private static int failures = 0;

    /** 样本A：合规。保证金1.5%/60万，等标期25日，总分100（30+50+20）。 */
    static final String SAMPLE_A = """
            第一章 招标公告
            项目预算金额为4000万元。招标公告发布日期：2026-01-05。
            投标文件递交截止时间为2026-01-30 09:30，逾期不予受理。
            第二章 投标人须知
            投标保证金为项目预算的1.5%，金额为60万元，应在投标截止前缴纳。
            第三章 评标办法
            本项目采用综合评分法，评标总分100分。其中价格分30分，技术分50分，商务分20分。
            """;

    /** 样本B：违规。保证金3%/120万，等标期15日，总分110。 */
    static final String SAMPLE_B = """
            第一章 招标公告
            最高限价3000万元。公告发布时间为2026年3月2日。
            投标截止时间为2026年3月17日10时00分。
            第二章 投标人须知
            投标保证金按最高限价的3%缴纳，金额120万元。
            第三章 评标办法
            评分总分110分，价格分40分，技术分50分，商务分20分。
            """;

    /** 样本C：边界+中文表述。保证金百分之二/80万元（恰达上限），等标期二十日，百分制无显式总分。 */
    static final String SAMPLE_C = """
            招标公告：本项目估算价5000万元，招标文件获取时间为2026/5/6至2026/5/12。
            投标截止时间：2026/5/26。等标期不少于二十日。
            投标人须知：投标保证金为估算价的百分之二，金额为80万元。
            评标办法采用百分制，价格分40分，技术分40分，商务分20分。
            """;

    public static void main(String[] args) {
        DocumentFactExtractor extractor = new DocumentFactExtractor();
        DocumentFacts a = extractor.extract(SAMPLE_A);
        DocumentFacts b = extractor.extract(SAMPLE_B);
        DocumentFacts c = extractor.extract(SAMPLE_C);

        print("样本A（合规）", a);
        print("样本B（违规）", b);
        print("样本C（边界/中文）", c);

        // 样本A
        checkNum("A budget", a.budgetAmount().orElse(null), "40000000");
        checkNum("A guaranteeAmount", a.guaranteeAmount().orElse(null), "600000");
        checkNum("A guaranteeRatio", a.guaranteeRatio().orElse(null), "0.015");
        checkDate("A publish", a.publishDate().orElse(null), LocalDate.of(2026, 1, 5));
        checkDate("A deadline", a.bidDeadline().orElse(null), LocalDate.of(2026, 1, 30));
        checkNum("A scoreTotal", a.scoreTotal().orElse(null), "100");
        check("A scoreItems=3", a.scoreItems().size() == 3);

        // 样本B
        checkNum("B budget", b.budgetAmount().orElse(null), "30000000");
        checkNum("B guaranteeAmount", b.guaranteeAmount().orElse(null), "1200000");
        checkNum("B guaranteeRatio", b.guaranteeRatio().orElse(null), "0.03");
        checkDate("B publish", b.publishDate().orElse(null), LocalDate.of(2026, 3, 2));
        checkDate("B deadline", b.bidDeadline().orElse(null), LocalDate.of(2026, 3, 17));
        checkNum("B scoreTotal", b.scoreTotal().orElse(null), "110");

        // 样本C
        checkNum("C budget", c.budgetAmount().orElse(null), "50000000");
        checkNum("C guaranteeAmount", c.guaranteeAmount().orElse(null), "800000");
        checkNum("C guaranteeRatio", c.guaranteeRatio().orElse(null), "0.02");
        checkDate("C publish", c.publishDate().orElse(null), LocalDate.of(2026, 5, 6));
        checkDate("C deadline", c.bidDeadline().orElse(null), LocalDate.of(2026, 5, 26));
        checkNum("C statedBidDays", c.statedBidDays().orElse(null), "20");
        checkNum("C scoreTotal(百分制推断)", c.scoreTotal().orElse(null), "100");

        // 空文本不猜
        DocumentFacts empty = extractor.extract("本文件无关键字段。");
        check("empty 无事实", empty.all().isEmpty());

        if (failures > 0) {
            System.out.println("SPIKE FAILED: " + failures + " 项断言失败");
            System.exit(1);
        }
        System.out.println("SPIKE OK: 全部断言通过");
    }

    private static void print(String title, DocumentFacts facts) {
        System.out.println("== " + title + " ==");
        facts.all().values().stream()
                .sorted((x, y) -> x.fieldName().compareTo(y.fieldName()))
                .forEach(f -> System.out.printf("  %-24s %-14s conf=%.2f [%s] %s%n",
                        f.fieldName(), f.valueText(), f.confidence(), f.sourceKind(), f.evidenceQuote()));
        facts.publishDate().ifPresent(p -> facts.bidDeadline().ifPresent(d ->
                System.out.println("  等标期(日期差) = " + ChronoUnit.DAYS.between(p, d) + " 日")));
        if (!facts.scoreItems().isEmpty()) {
            BigDecimal sum = facts.scoreItems().values().stream()
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            System.out.println("  评分大项合计 = " + sum.toPlainString() + " " + facts.scoreItems());
        }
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
}
