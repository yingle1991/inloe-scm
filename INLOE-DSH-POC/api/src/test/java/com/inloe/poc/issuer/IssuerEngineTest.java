package com.inloe.poc.issuer;

import com.inloe.poc.issuer.engine.CheckResult;
import com.inloe.poc.issuer.engine.CheckResult.Certainty;
import com.inloe.poc.issuer.engine.CheckResult.Outcome;
import com.inloe.poc.issuer.engine.DispositionPolicy;
import com.inloe.poc.issuer.engine.DispositionPolicy.Disposition;
import com.inloe.poc.issuer.engine.RuleCheckpoint;
import com.inloe.poc.issuer.engine.RuleEngine;
import com.inloe.poc.issuer.engine.SampleRules;
import com.inloe.poc.issuer.facts.DocumentFactExtractor;
import com.inloe.poc.issuer.facts.DocumentFacts;
import java.util.List;
import java.util.Map;

/**
 * 执行器框架 + 3 条样板规则端到端测试（W1④）：抽取 → 判定。
 * 无 JUnit 依赖的 main harness，断言失败退出码非 0。
 * 验收口径：样板规则对构造样本命中/不命中判定正确（dev-plan §7 W1）。
 */
public final class IssuerEngineTest {

    private static int failures = 0;

    public static void main(String[] args) {
        DocumentFactExtractor extractor = new DocumentFactExtractor();
        RuleEngine engine = RuleEngine.defaultEngine();
        List<RuleCheckpoint> rules = SampleRules.checkpoints();

        // 样本A 合规：三条全 PASS
        List<CheckResult> a = engine.run(rules, extractor.extract(IssuerFactsSpikeTest.SAMPLE_A));
        print("样本A（合规）", a);
        checkOutcome("A 1.6.1", a.get(0), Outcome.PASS);
        checkOutcome("A 1.5.1", a.get(1), Outcome.PASS);
        checkOutcome("A 3.2", a.get(2), Outcome.PASS);

        // 样本B 违规：三条全 HIT 且 hard
        List<CheckResult> b = engine.run(rules, extractor.extract(IssuerFactsSpikeTest.SAMPLE_B));
        print("样本B（违规）", b);
        checkOutcome("B 1.6.1", b.get(0), Outcome.HIT);
        checkOutcome("B 1.5.1", b.get(1), Outcome.HIT);
        checkOutcome("B 3.2", b.get(2), Outcome.HIT);
        check("B 命中均为hard", b.stream().allMatch(r -> r.certainty() == Certainty.HARD));
        check("B 命中带证据", b.stream().allMatch(r -> r.evidenceQuote() != null
                && !r.evidenceQuote().isBlank()));
        check("B 命中带实测vs阈值", b.stream().allMatch(r -> r.measuredValue() != null
                && r.thresholdValue() != null));

        // 样本C 边界：恰达上限/恰20日/总分100 → 全 PASS（边界不误报）
        List<CheckResult> c = engine.run(rules, extractor.extract(IssuerFactsSpikeTest.SAMPLE_C));
        print("样本C（边界）", c);
        checkOutcome("C 1.6.1 边界2%/80万", c.get(0), Outcome.PASS);
        checkOutcome("C 1.5.1 边界20日", c.get(1), Outcome.PASS);
        checkOutcome("C 3.2 百分制", c.get(2), Outcome.PASS);

        // 字段全缺失：三条全 UNJUDGED，不猜不误报
        List<CheckResult> empty = engine.run(rules, extractor.extract("本文件无关键字段。"));
        print("空字段", empty);
        check("空字段全未判定", empty.stream().allMatch(r -> r.outcome() == Outcome.UNJUDGED));

        // 派生比例：只给金额+预算（100万/4000万=2.5%）→ HIT 且 suspect（置信度降级）
        DocumentFacts derived = extractor.extract(
                "项目预算4000万元。投标保证金金额为100万元。");
        List<CheckResult> d = engine.run(List.of(SampleRules.guarantee()), derived);
        print("派生比例", d);
        checkOutcome("派生比例命中", d.get(0), Outcome.HIT);
        check("派生比例suspect", d.get(0).certainty() == Certainty.SUSPECT);

        // 未实现执行器（semantic 属 B 类）不拖垮整轮
        RuleCheckpoint keyword = new RuleCheckpoint("1.1.3#1", "1.1.3", "无关资质语义判定",
                "serious", RuleCheckpoint.ExecutorType.SEMANTIC, RuleCheckpoint.ThresholdKind.LEGAL,
                Map.of("words", List.of("国有企业")));
        List<CheckResult> mixed = engine.run(
                List.of(keyword, SampleRules.guarantee()),
                extractor.extract(IssuerFactsSpikeTest.SAMPLE_B));
        checkOutcome("semantic未实现记未判定", mixed.get(0), Outcome.UNJUDGED);
        checkOutcome("整轮不中断", mixed.get(1), Outcome.HIT);

        // 处置二维映射（dev-plan §1.2）
        check("fatal+hard=阻断", DispositionPolicy.map("fatal", Certainty.HARD,
                RuleCheckpoint.ThresholdKind.LEGAL) == Disposition.BLOCKER);
        check("fatal+suspect=必改", DispositionPolicy.map("fatal", Certainty.SUSPECT,
                RuleCheckpoint.ThresholdKind.LEGAL) == Disposition.MUST_FIX);
        check("fatal+warning=提示", DispositionPolicy.map("fatal", Certainty.WARNING,
                RuleCheckpoint.ThresholdKind.LEGAL) == Disposition.FIX_ADVICE);
        check("经验阈值不进阻断档", DispositionPolicy.map("fatal", Certainty.HARD,
                RuleCheckpoint.ThresholdKind.EXPERIENCE) == Disposition.MUST_FIX);
        check("serious+hard=必改", DispositionPolicy.map("serious", Certainty.HARD,
                RuleCheckpoint.ThresholdKind.LEGAL) == Disposition.MUST_FIX);
        check("general+suspect=优化", DispositionPolicy.map("general", Certainty.SUSPECT,
                RuleCheckpoint.ThresholdKind.LEGAL) == Disposition.OPTIMIZE);

        if (failures > 0) {
            System.out.println("ENGINE TEST FAILED: " + failures + " 项断言失败");
            System.exit(1);
        }
        System.out.println("ENGINE TEST OK: 全部断言通过");
    }

    private static void print(String title, List<CheckResult> results) {
        System.out.println("== " + title + " ==");
        for (CheckResult r : results) {
            System.out.printf("  %-8s %-9s %-8s 实测[%s] 阈值[%s] %s%n",
                    r.ruleId(), r.outcome(), r.certainty(),
                    r.measuredValue(), r.thresholdValue(), r.message());
        }
        System.out.println();
    }

    private static void check(String name, boolean ok) {
        if (!ok) {
            failures++;
            System.out.println("FAIL " + name);
        }
    }

    private static void checkOutcome(String name, CheckResult result, Outcome expected) {
        if (result.outcome() != expected) {
            failures++;
            System.out.println("FAIL " + name + " expected=" + expected
                    + " actual=" + result.outcome() + " msg=" + result.message());
        }
    }
}
