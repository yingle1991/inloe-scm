package com.inloe.poc.issuer;

import com.inloe.poc.issuer.engine.CheckResult;
import com.inloe.poc.issuer.engine.RuleCatalog;
import com.inloe.poc.issuer.engine.RuleEngine;
import com.inloe.poc.issuer.facts.DocumentFactExtractor;
import com.inloe.poc.issuer.facts.DocumentFacts;
import com.inloe.poc.issuer.facts.FactValue;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * #75 字段抽取补齐+质保金误报修复回归（构造文本，非真实样本）：
 * 技术条款评分分部、单一大项100、有效期/审计年限/质保金比例契约字段、
 * 质保金退还间隔表述、编号标题资格章节、会签转轨迹核对NA。
 * 无 JUnit 依赖的 main harness，断言失败退出码非 0。
 */
public final class IssuerFieldExtraction75Test {

    private static int failures = 0;
    private static int assertions = 0;

    public static void main(String[] args) {
        DocumentFactExtractor extractor = new DocumentFactExtractor();

        DocumentFacts sections = extractor.extract(
                "评分标准：商务部分（70分）\n技术条款评分（30分）\n价格分满分40分。");
        checkNum("技术条款评分分部总分100", sections.scoreTotal().orElse(null), "100");
        checkNum("商务分大项70", sections.scoreItems().get("商务分"), "70");
        checkNum("技术分大项30", sections.scoreItems().get("技术分"), "30");

        DocumentFacts single = extractor.extract("评分标准：商务部分（100分）");
        checkNum("单一大项100推断总分", single.scoreTotal().orElse(null), "100");

        DocumentFacts fields = extractor.extract(
                "投标有效期为90天。近三年（2023、2024、2025年）的审计报告须提供。"
                        + "合同总价的10%作为质保金，质保期满后一次性无息支付。"
                        + "履约保证金为合同价的5%。采购方式：公开招标。本项目依法必须招标。");
        checkNum("投标有效期90", fields.num(DocumentFacts.BID_VALIDITY_DAYS).orElse(null), "90");
        checkNum("审计年限3", fields.num(DocumentFacts.AUDIT_REPORT_YEARS).orElse(null), "3");
        checkNum("质保金比例契约字段0.10",
                fields.num(DocumentFacts.QUALITY_BOND_RATIO).orElse(null), "0.10");
        checkNum("履约保证金比例0.05",
                fields.num(DocumentFacts.PERFORMANCE_BOND_RATIO).orElse(null), "0.05");
        check("采购方式抽取", fields.get(DocumentFacts.PROCUREMENT_METHOD)
                .map(f -> "公开招标".equals(f.valueText())).orElse(false));
        check("依法必须招标抽取", fields.get(DocumentFacts.MANDATORY_BIDDING)
                .map(f -> "是".equals(f.valueText())).orElse(false));

        DocumentFacts ceiling = extractor.extract("最高投标限价为500万元，预算金额600万元。");
        checkNum("最高限价抽取", ceiling.num(DocumentFacts.CEILING_PRICE).orElse(null), "5000000");

        DocumentFacts times = extractor.extract(
                "投标截止时间：2026年3月20日9时30分。开标时间：2026年3月20日9时30分。");
        check("截止时刻抽取", times.get(DocumentFacts.BID_DEADLINE_AT)
                .map(f -> "2026-03-20T09:30".equals(f.valueText())).orElse(false));
        check("开标时刻抽取", times.get(DocumentFacts.BID_OPENING_AT)
                .map(f -> "2026-03-20T09:30".equals(f.valueText())).orElse(false));

        // 质保金退还间隔表述不再误报；真缺失仍报；投标保证金退还不冒充
        check("质保期满无息支付不报缺失",
                outcome(run("合同总价的10%作为质保金，质保期满后一次性无息支付。"), "1.6.3#2")
                        == CheckResult.Outcome.PASS);
        check("质保金真缺失仍报",
                outcome(run("本合同无其他约定。"), "1.6.3#2") == CheckResult.Outcome.HIT);
        check("投标保证金退还不冒充质保金约定",
                outcome(run("投标保证金退还：开标后五日内无息退还。"), "1.6.3#2")
                        == CheckResult.Outcome.HIT);

        // 编号标题资格章节可定位（此前只认第X章，恒未找到）
        String qual = "1．投标人资格要求\n投标人须在本地设有服务机构。\n2．评标办法\n综合评分。";
        check("资格章节定位后售后门槛可判",
                outcome(run(qual), "1.2.4#1") == CheckResult.Outcome.HIT);
        String qualClean = "二、投标人资格要求\n投标人须具备独立法人资格。\n三、评标办法\n综合评分。";
        check("资格章节无售后门槛判通过",
                outcome(run(qualClean), "1.2.4#1") == CheckResult.Outcome.PASS);

        // 会签转轨迹核对 NA，不落命中
        check("会签记NA轨迹核对",
                outcome(run("本合同无其他约定。"), "2.10#1") == CheckResult.Outcome.NA);

        System.out.println("IssuerFieldExtraction75Test assertions=" + assertions
                + " failures=" + failures);
        if (failures > 0) {
            System.exit(1);
        }
    }

    private static Map<String, CheckResult> run(String text) {
        DocumentFacts facts = new DocumentFactExtractor().extract(text);
        facts.put(new FactValue("document_text", text, null, null, "text", 1.0, "rule", "原文"));
        facts.putMetadata(new FactValue("procurement_method", "公开招标",
                null, null, "text", 1.0, "metadata", "test"));
        List<CheckResult> results = RuleCatalog.applyDocumentType(
                RuleEngine.defaultEngine().run(RuleCatalog.checkpoints(), facts),
                RuleCatalog.DocumentType.TENDER);
        return results.stream().collect(Collectors.toMap(
                CheckResult::checkpointId, Function.identity(), (a, b) -> a));
    }

    private static CheckResult.Outcome outcome(Map<String, CheckResult> results, String cp) {
        CheckResult r = results.get(cp);
        return r == null ? null : r.outcome();
    }

    private static void check(String name, boolean ok) {
        assertions++;
        if (!ok) {
            failures++;
            System.out.println("FAIL " + name);
        }
    }

    private static void checkNum(String name, BigDecimal actual, String expected) {
        check(name + " actual=" + actual,
                actual != null && actual.compareTo(new BigDecimal(expected)) == 0);
    }
}
