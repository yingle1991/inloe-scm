package com.inloe.poc.issuer;

import com.inloe.poc.issuer.engine.CheckResult;
import com.inloe.poc.issuer.engine.CheckResult.Certainty;
import com.inloe.poc.issuer.engine.CheckResult.Outcome;
import com.inloe.poc.issuer.engine.DispositionPolicy;
import com.inloe.poc.issuer.engine.DispositionPolicy.Disposition;
import com.inloe.poc.issuer.engine.FieldNames;
import com.inloe.poc.issuer.engine.RuleCatalog;
import com.inloe.poc.issuer.engine.RuleCheckpoint;
import com.inloe.poc.issuer.engine.RuleEngine;
import com.inloe.poc.issuer.facts.DocumentFacts;
import com.inloe.poc.issuer.facts.FactValue;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * W2 A 类规则目录逐条覆盖测试：65 条规则每条验（含公平竞争 5.1–5.11）
 * 合规 PASS / 违规 HIT 带证据 / 边界不误报 / 字段缺失 UNJUDGED。
 * 无 JUnit 依赖的 main harness，断言失败退出码非 0。
 */
public final class IssuerRuleCatalogTest {

    private static int failures = 0;
    private static int assertions = 0;

    /** boundary 期望：PASS / SUSPECT_HIT（降疑似不硬判）/ UNJUDGED。 */
    private record Fx(DocumentFacts pass, DocumentFacts hit, DocumentFacts boundary, String boundaryExpect) {
    }

    public static void main(String[] args) {
        RuleEngine engine = RuleEngine.defaultEngine();
        List<RuleCheckpoint> catalog = RuleCatalog.checkpoints();
        Map<String, List<RuleCheckpoint>> byRule = catalog.stream()
                .collect(Collectors.groupingBy(RuleCheckpoint::ruleId, LinkedHashMap::new, Collectors.toList()));

        // 目录规模与类型分布（按规则计，首判定点类型=标注表执行器类型）
        check("规则65条", byRule.size() == 65);
        check("判定点73个", catalog.size() == 73);
        check("判定点编号唯一", catalog.stream().map(RuleCheckpoint::checkpointId).distinct().count() == 73);
        Map<RuleCheckpoint.ExecutorType, Long> byType = byRule.values().stream()
                .collect(Collectors.groupingBy(cps -> cps.get(0).executorType(), Collectors.counting()));
        check("keyword18", byType.get(RuleCheckpoint.ExecutorType.KEYWORD) == 18L);
        check("numeric9", byType.get(RuleCheckpoint.ExecutorType.NUMERIC) == 9L);
        check("date_interval9", byType.get(RuleCheckpoint.ExecutorType.DATE_INTERVAL) == 9L);
        check("score_arith5", byType.get(RuleCheckpoint.ExecutorType.SCORE_ARITH) == 5L);
        check("cross_field2", byType.get(RuleCheckpoint.ExecutorType.CROSS_FIELD) == 2L);
        check("completeness22", byType.get(RuleCheckpoint.ExecutorType.COMPLETENESS) == 22L);
        check("未覆盖A类13条附原因", RuleCatalog.uncoveredA().size() == 13);

        // 字段全缺失：全部 UNJUDGED 且无执行器未实现
        List<CheckResult> empty = engine.run(catalog, new DocumentFacts());
        check("空字段全未判定", empty.stream().allMatch(r -> r.outcome() == Outcome.UNJUDGED));
        check("六型执行器均已实现", empty.stream()
                .noneMatch(r -> r.message() != null && r.message().contains("执行器未实现")));

        Map<String, Fx> fixtures = fixtures();
        check("夹具覆盖全部65条", fixtures.keySet().equals(byRule.keySet()));

        for (Map.Entry<String, List<RuleCheckpoint>> e : byRule.entrySet()) {
            String ruleId = e.getKey();
            Fx fx = fixtures.get(ruleId);
            if (fx == null) {
                check(ruleId + " 夹具存在", false);
                continue;
            }
            List<CheckResult> pass = engine.run(e.getValue(), fx.pass());
            check(ruleId + " 合规PASS " + summarize(pass),
                    pass.stream().allMatch(r -> r.outcome() == Outcome.PASS));

            List<CheckResult> hit = engine.run(e.getValue(), fx.hit());
            check(ruleId + " 违规HIT " + summarize(hit),
                    hit.stream().anyMatch(r -> r.outcome() == Outcome.HIT));
            check(ruleId + " HIT带证据与实测阈值", hit.stream()
                    .filter(r -> r.outcome() == Outcome.HIT)
                    .allMatch(r -> r.evidenceQuote() != null && !r.evidenceQuote().isBlank()
                            && r.measuredValue() != null && r.thresholdValue() != null));
            if (e.getValue().get(0).executorType() == RuleCheckpoint.ExecutorType.COMPLETENESS) {
                check(ruleId + " 完整性缺失默认suspect", hit.stream()
                        .filter(r -> r.outcome() == Outcome.HIT)
                        .allMatch(r -> r.certainty() == Certainty.SUSPECT));
            }

            List<CheckResult> boundary = engine.run(e.getValue(), fx.boundary());
            switch (fx.boundaryExpect()) {
                case "PASS" -> check(ruleId + " 边界不误报 " + summarize(boundary),
                        boundary.stream().allMatch(r -> r.outcome() == Outcome.PASS));
                case "SUSPECT_HIT" -> check(ruleId + " 边界降疑似不硬判 " + summarize(boundary),
                        boundary.stream().anyMatch(r -> r.outcome() == Outcome.HIT
                                        && r.certainty() == Certainty.SUSPECT)
                                && boundary.stream().noneMatch(r -> r.outcome() == Outcome.HIT
                                        && r.certainty() == Certainty.HARD));
                case "UNJUDGED" -> check(ruleId + " 边界不可判记未判定 " + summarize(boundary),
                        boundary.stream().allMatch(r -> r.outcome() == Outcome.UNJUDGED));
                default -> check(ruleId + " 边界期望合法", false);
            }
        }

        specials(engine, byRule);

        System.out.printf("断言 %d 项，失败 %d 项%n", assertions, failures);
        if (failures > 0) {
            System.out.println("RULE CATALOG TEST FAILED");
            System.exit(1);
        }
        System.out.println("RULE CATALOG TEST OK: 65条规则逐条覆盖全部通过");
    }

    /** 多判定点/条件档/处置映射等专项。 */
    private static void specials(RuleEngine engine, Map<String, List<RuleCheckpoint>> byRule) {

        // 公平竞争去重：5.5 评分表述不触发 1.1.4 资格地域业绩；5.6 评分表述不触发 1.1.1 资格所有制
        check("5.5命中且1.1.4不双报", engine.run(byRule.get("5.5"), t("本地业绩加分2分。"))
                        .stream().anyMatch(r -> r.outcome() == Outcome.HIT)
                && engine.run(byRule.get("1.1.4"), t("本地业绩加分2分。"))
                        .stream().noneMatch(r -> r.outcome() == Outcome.HIT));
        check("5.6命中且1.1.1不双报", engine.run(byRule.get("5.6"), t("国有企业加分2分。"))
                        .stream().anyMatch(r -> r.outcome() == Outcome.HIT)
                && engine.run(byRule.get("1.1.1"), t("国有企业加分2分。"))
                        .stream().noneMatch(r -> r.outcome() == Outcome.HIT));
        check("5.11抽签硬判数量上限降疑似", engine.run(byRule.get("5.11"), t("以抽签确定中标人。"))
                        .stream().anyMatch(r -> r.outcome() == Outcome.HIT
                                && r.certainty() == Certainty.HARD)
                && engine.run(byRule.get("5.11"), t("入围投标人不超过5家。"))
                        .stream().anyMatch(r -> r.outcome() == Outcome.HIT
                                && r.certainty() == Certainty.SUSPECT));
        // 1.6.4 比例判定点单独违规
        check("1.6.4 履约保证金比例超限HIT", engine.run(byRule.get("1.6.4"),
                facts(FieldNames.PERFORMANCE_BOND_RATIO, 0.15,
                        FieldNames.PERFORMANCE_BOND_DUPLICATE_FLAG, 0))
                .stream().anyMatch(r -> r.outcome() == Outcome.HIT));
        // 3.4.1 下浮偏离经验带只 WARNING，超预算才硬命中
        List<CheckResult> warn = engine.run(byRule.get("3.4.1"),
                facts(DocumentFacts.BUDGET_AMOUNT, 10_000_000, FieldNames.CEILING_PRICE, 9_800_000));
        check("3.4.1 经验带外WARNING", warn.get(0).outcome() == Outcome.HIT
                && warn.get(0).certainty() == Certainty.WARNING);
        // 1.5.6 非强制公示1日 PASS；条件未知且介于两档 UNJUDGED
        check("1.5.6 非强制1日PASS", engine.run(byRule.get("1.5.6"),
                facts(FieldNames.PUBLICITY_START_DATE, d(3, 1), FieldNames.PUBLICITY_END_DATE, d(3, 2),
                        FieldNames.MANDATORY_BIDDING, "否"))
                .get(0).outcome() == Outcome.PASS);
        check("1.5.6 条件未知介于两档UNJUDGED", engine.run(byRule.get("1.5.6"),
                facts(FieldNames.PUBLICITY_START_DATE, d(3, 1), FieldNames.PUBLICITY_END_DATE, d(3, 3)))
                .get(0).outcome() == Outcome.UNJUDGED);
        // 1.5.8 谈判磋商公告1日 PASS
        check("1.5.8 谈判磋商1日PASS", engine.run(byRule.get("1.5.8"),
                facts(FieldNames.ANNOUNCEMENT_DATE, d(1, 1), FieldNames.REGISTRATION_DEADLINE, d(1, 2),
                        FieldNames.PROCUREMENT_METHOD, "竞争性谈判"))
                .get(0).outcome() == Outcome.PASS);
        // 1.3.3 主观分超限但有量化细则 PASS；超限且文本缺失 UNJUDGED
        check("1.3.3 有细则PASS", engine.run(byRule.get("1.3.3"),
                facts(FieldNames.SUBJECTIVE_SCORE_RATIO, 0.5,
                        FieldNames.DOCUMENT_TEXT, "评分细则：每档分值明确。"))
                .get(0).outcome() == Outcome.PASS);
        check("1.3.3 超限无文本UNJUDGED", engine.run(byRule.get("1.3.3"),
                facts(FieldNames.SUBJECTIVE_SCORE_RATIO, 0.5))
                .get(0).outcome() == Outcome.UNJUDGED);
        // 2.15 招标方式不适用记 NA；2.1 直接采购不适用记 NA
        check("2.15 招标不适用NA", engine.run(byRule.get("2.15"),
                facts(FieldNames.PROCUREMENT_METHOD, "公开招标",
                        FieldNames.DOCUMENT_TEXT, "本文件内容如下。"))
                .get(0).outcome() == Outcome.NA);
        check("2.1 直接采购不适用NA", engine.run(byRule.get("2.1"),
                facts(FieldNames.PROCUREMENT_METHOD, "直接采购",
                        FieldNames.DOCUMENT_TEXT, "本文件内容如下。"))
                .get(0).outcome() == Outcome.NA);
        check("2.1 方式未知UNJUDGED", engine.run(byRule.get("2.1"),
                facts(FieldNames.DOCUMENT_TEXT, "本文件内容如下。"))
                .get(0).outcome() == Outcome.UNJUDGED);
        // 1.2.4 命中只在评标章节不判（已在夹具合规例覆盖），资格章节命中 HARD
        List<CheckResult> qual = engine.run(byRule.get("1.2.4"),
                facts(FieldNames.DOCUMENT_TEXT, "【资格要求】\n投标人须在本地设有服务机构。"));
        check("1.2.4 资格章节命中HARD", qual.get(0).outcome() == Outcome.HIT
                && qual.get(0).certainty() == Certainty.HARD);
        // 1.1.5 排斥联合体命中降 suspect（合理理由待人工确认）
        List<CheckResult> joint = engine.run(byRule.get("1.1.5"),
                facts(FieldNames.DOCUMENT_TEXT, "本项目不接受联合体投标。"));
        check("1.1.5 命中SUSPECT", joint.get(0).certainty() == Certainty.SUSPECT);
        // 处置二维映射沿用：完整性致命+suspect=必改，建议+suspect=优化
        check("fatal+suspect+NONE=必改", DispositionPolicy.map("fatal", Certainty.SUSPECT,
                RuleCheckpoint.ThresholdKind.NONE) == Disposition.MUST_FIX);
        check("suggestion+suspect=优化", DispositionPolicy.map("suggestion", Certainty.SUSPECT,
                RuleCheckpoint.ThresholdKind.NONE) == Disposition.OPTIMIZE);
    }

    private static Map<String, Fx> fixtures() {
        Map<String, Fx> m = new LinkedHashMap<>();
        String generic = "本文件内容如下，请仔细阅读。";

        // keyword
        m.put("1.1.1", fx(t("各类所有制企业均可参加投标。"), t("投标人须为国有企业。"),
                t("不得要求投标人须为国有企业。"), "SUSPECT_HIT"));
        m.put("1.1.4", fx(t("投标人须具有类似项目业绩。"), t("投标人须具有本市业绩。"),
                t("投标人须具有本市业绩或同等业绩。"), "SUSPECT_HIT"));
        m.put("1.1.5", fx(t("本项目接受联合体投标。"), t("本项目不接受联合体投标。"),
                t("不得禁止联合体投标。"), "SUSPECT_HIT"));
        m.put("1.1.6", fx(t("社保缴纳地不限，分支机构设立地不限。"), t("投标人须在本地缴纳社保。"),
                t("不得要求投标人在本地缴纳社保。"), "SUSPECT_HIT"));
        m.put("1.1.7", fx(t("投标人依法纳税、人员配置满足履约即可。"), t("投标人年纳税额须达到100万元。"),
                t("不得设置年纳税额门槛。"), "SUSPECT_HIT"));
        m.put("1.2.4", fx(t("【资格要求】\n投标人依法设立即可。\n【评标办法】\n本地服务机构加2分。"),
                t("【资格要求】\n投标人须在本地设有服务机构。\n【评标办法】\n综合评分。"),
                t("投标人须在本地设有服务机构。"), "UNJUDGED"));
        m.put("1.6.2", fx(t("保证金可采用保函或保证保险形式。"), t("保证金仅接受现金转账。"),
                t("不得要求保证金仅接受现金形式。"), "SUSPECT_HIT"));


        // 公平竞争 5.x keyword（5.12 为 B 类只登记，不在目录）
        m.put("5.1", fx(t("投标人依法设立、具备履约能力即可参加。"), t("本项目只能由指定供应商供货。"),
                t("不得限定只能由指定供应商供货。"), "SUSPECT_HIT"));
        m.put("5.2", fx(t("各地企业均可参加投标。"), t("本项目仅限本市企业参加。"),
                t("不得设置仅限本市企业的条件。"), "SUSPECT_HIT"));
        m.put("5.3", fx(t("投标人可独立投标或自愿组成联合体。"), t("外地企业须联合本地企业方可投标。"),
                t("不得要求外地企业须联合本地企业。"), "SUSPECT_HIT"));
        m.put("5.4", fx(t("投标人须具备法定执业资格。"), t("投标人须为行业协会会员。"),
                t("不得要求投标人须为行业协会会员。"), "SUSPECT_HIT"));
        m.put("5.5", fx(t("业绩评分按项目规模与完成质量计分。"), t("本地业绩加分2分。"),
                t("不得设置本地业绩加分。"), "SUSPECT_HIT"));
        m.put("5.6", fx(t("评分不区分所有制与注册地。"), t("国有企业加分2分。"),
                t("不得设置国有企业加分。"), "SUSPECT_HIT"));
        m.put("5.7", fx(t("报名后即可获取招标文件。"), t("投标前须备案，备案后方可参加投标。"),
                t("不得要求投标前须备案。"), "SUSPECT_HIT"));
        m.put("5.8", fx(t("保函可由任意合法金融机构开具。"), t("投标人须缴纳诚信保证金。"),
                t("不得要求缴纳诚信保证金。"), "SUSPECT_HIT"));
        m.put("5.9", fx(t("各投标人费用标准一致。"), t("本地企业免缴投标保证金。"),
                t("不得设置本地企业免缴保证金。"), "SUSPECT_HIT"));
        m.put("5.10", fx(t("招标文件可在线下载获取。"), t("法定代表人须到场领取招标文件。"),
                t("不得要求法定代表人须到场领取招标文件。"), "SUSPECT_HIT"));
        m.put("5.11", fx(t("中标人由评标委员会评审推荐确定。"), t("以抽签确定中标人。"),
                t("入围投标人不超过5家。"), "SUSPECT_HIT"));

        // numeric
        m.put("1.1.2", fx(
                facts(DocumentFacts.BUDGET_AMOUNT, 10_000_000,
                        FieldNames.REGISTERED_CAPITAL_REQUIREMENT, 500_000,
                        FieldNames.REVENUE_REQUIREMENT, 10_000_000,
                        FieldNames.ASSET_TOTAL_REQUIREMENT_FLAG, 0),
                facts(DocumentFacts.BUDGET_AMOUNT, 10_000_000,
                        FieldNames.REGISTERED_CAPITAL_REQUIREMENT, 2_000_000,
                        FieldNames.REVENUE_REQUIREMENT, 10_000_000,
                        FieldNames.ASSET_TOTAL_REQUIREMENT_FLAG, 0),
                facts(DocumentFacts.BUDGET_AMOUNT, 10_000_000,
                        FieldNames.REGISTERED_CAPITAL_REQUIREMENT, 1_000_000,
                        FieldNames.REVENUE_REQUIREMENT, 20_000_000,
                        FieldNames.ASSET_TOTAL_REQUIREMENT_FLAG, 0), "PASS"));
        m.put("1.1.8", fx(facts(FieldNames.AUDIT_REPORT_YEARS, 2),
                facts(FieldNames.AUDIT_REPORT_YEARS, 5),
                facts(FieldNames.AUDIT_REPORT_YEARS, 3), "PASS"));
        m.put("1.6.1", fx(
                facts(DocumentFacts.GUARANTEE_RATIO, 0.015, DocumentFacts.GUARANTEE_AMOUNT, 600_000),
                facts(DocumentFacts.GUARANTEE_RATIO, 0.03, DocumentFacts.GUARANTEE_AMOUNT, 1_200_000),
                facts(DocumentFacts.GUARANTEE_RATIO, 0.02, DocumentFacts.GUARANTEE_AMOUNT, 800_000), "PASS"));
        m.put("1.6.3", fx(
                facts(FieldNames.QUALITY_BOND_RATIO, 0.02,
                        FieldNames.DOCUMENT_TEXT, "质保金退还期限为验收后一年。"),
                facts(FieldNames.QUALITY_BOND_RATIO, 0.05,
                        FieldNames.DOCUMENT_TEXT, "质保金退还期限为验收后一年。"),
                facts(FieldNames.QUALITY_BOND_RATIO, 0.03,
                        FieldNames.DOCUMENT_TEXT, "质保金退还期限为验收后一年。"), "PASS"));
        m.put("1.6.4", fx(
                facts(FieldNames.PERFORMANCE_BOND_RATIO, 0.05,
                        FieldNames.PERFORMANCE_BOND_DUPLICATE_FLAG, 0),
                facts(FieldNames.PERFORMANCE_BOND_RATIO, 0.05,
                        FieldNames.PERFORMANCE_BOND_DUPLICATE_FLAG, 1),
                facts(FieldNames.PERFORMANCE_BOND_RATIO, 0.10,
                        FieldNames.PERFORMANCE_BOND_DUPLICATE_FLAG, 0), "PASS"));
        m.put("3.4.1", fx(
                facts(DocumentFacts.BUDGET_AMOUNT, 10_000_000, FieldNames.CEILING_PRICE, 9_300_000),
                facts(DocumentFacts.BUDGET_AMOUNT, 10_000_000, FieldNames.CEILING_PRICE, 10_500_000),
                facts(DocumentFacts.BUDGET_AMOUNT, 10_000_000, FieldNames.CEILING_PRICE, 9_500_000), "PASS"));
        m.put("3.4.4", fx(
                facts(DocumentFacts.BUDGET_AMOUNT, 10_000_000,
                        FieldNames.PERFORMANCE_AMOUNT_REQUIREMENT, 10_000_000),
                facts(DocumentFacts.BUDGET_AMOUNT, 10_000_000,
                        FieldNames.PERFORMANCE_AMOUNT_REQUIREMENT, 30_000_000),
                facts(DocumentFacts.BUDGET_AMOUNT, 10_000_000,
                        FieldNames.PERFORMANCE_AMOUNT_REQUIREMENT, 20_000_000), "PASS"));
        m.put("4.2.3", fx(
                facts(FieldNames.PAYMENT_PERIOD_DAYS, 90, FieldNames.PREPAYMENT_RATIO, 0.2),
                facts(FieldNames.PAYMENT_PERIOD_DAYS, 240, FieldNames.PREPAYMENT_RATIO, 0.2),
                facts(FieldNames.PAYMENT_PERIOD_DAYS, 180, FieldNames.PREPAYMENT_RATIO, 0.10), "PASS"));
        m.put("4.3.4", fx(
                facts(FieldNames.POST_ACCEPTANCE_PAYMENT_RATIO, 0.8,
                        FieldNames.RETENTION_PAYMENT_RATIO, 0.1),
                facts(FieldNames.POST_ACCEPTANCE_PAYMENT_RATIO, 0.5,
                        FieldNames.RETENTION_PAYMENT_RATIO, 0.1),
                facts(FieldNames.POST_ACCEPTANCE_PAYMENT_RATIO, 0.70,
                        FieldNames.RETENTION_PAYMENT_RATIO, 0.30), "PASS"));

        // date_interval
        m.put("1.5.1", fx(
                facts(DocumentFacts.PUBLISH_DATE, d(1, 1), DocumentFacts.BID_DEADLINE, d(1, 25),
                        FieldNames.PREQUAL_SALE_DAYS, 7),
                facts(DocumentFacts.PUBLISH_DATE, d(1, 1), DocumentFacts.BID_DEADLINE, d(1, 15),
                        FieldNames.PREQUAL_SALE_DAYS, 7),
                facts(DocumentFacts.PUBLISH_DATE, d(1, 1), DocumentFacts.BID_DEADLINE, d(1, 21),
                        FieldNames.PREQUAL_SALE_DAYS, 5), "PASS"));
        m.put("1.5.2", fx(
                facts(FieldNames.FILE_SALE_END_DATE, d(1, 20), DocumentFacts.BID_DEADLINE, d(1, 25)),
                facts(FieldNames.FILE_SALE_END_DATE, d(1, 24), DocumentFacts.BID_DEADLINE, d(1, 25)),
                facts(FieldNames.FILE_SALE_END_DATE, d(1, 22), DocumentFacts.BID_DEADLINE, d(1, 25)), "PASS"));
        m.put("1.5.3", fx(
                facts(FieldNames.AMENDMENT_DATE, d(1, 10), FieldNames.NEW_BID_DEADLINE, d(1, 30)),
                facts(FieldNames.AMENDMENT_DATE, d(1, 10), FieldNames.NEW_BID_DEADLINE, d(1, 20)),
                facts(FieldNames.AMENDMENT_DATE, d(1, 10), FieldNames.NEW_BID_DEADLINE, d(1, 25)), "PASS"));
        m.put("1.5.4", fx(facts(FieldNames.BID_VALIDITY_DAYS, 120),
                facts(FieldNames.BID_VALIDITY_DAYS, 60),
                facts(FieldNames.BID_VALIDITY_DAYS, 90), "PASS"));
        m.put("1.5.6", fx(
                facts(FieldNames.PUBLICITY_START_DATE, d(3, 1), FieldNames.PUBLICITY_END_DATE, d(3, 5),
                        FieldNames.MANDATORY_BIDDING, "是"),
                facts(FieldNames.PUBLICITY_START_DATE, d(3, 1), FieldNames.PUBLICITY_END_DATE, d(3, 2),
                        FieldNames.MANDATORY_BIDDING, "是"),
                facts(FieldNames.PUBLICITY_START_DATE, d(3, 1), FieldNames.PUBLICITY_END_DATE, d(3, 4),
                        FieldNames.MANDATORY_BIDDING, "是"), "PASS"));
        m.put("1.5.7", fx(
                facts(FieldNames.AWARD_NOTICE_DATE, d(3, 1), FieldNames.CONTRACT_SIGNING_DATE, d(3, 20)),
                facts(FieldNames.AWARD_NOTICE_DATE, d(3, 1), FieldNames.CONTRACT_SIGNING_DATE, d(4, 15)),
                facts(FieldNames.AWARD_NOTICE_DATE, d(3, 1), FieldNames.CONTRACT_SIGNING_DATE, d(3, 31)), "PASS"));
        m.put("1.5.8", fx(
                facts(FieldNames.ANNOUNCEMENT_DATE, d(1, 1), FieldNames.REGISTRATION_DEADLINE, d(1, 5),
                        FieldNames.PROCUREMENT_METHOD, "询比价"),
                facts(FieldNames.ANNOUNCEMENT_DATE, d(1, 1), FieldNames.REGISTRATION_DEADLINE, d(1, 2),
                        FieldNames.PROCUREMENT_METHOD, "询比价"),
                facts(FieldNames.ANNOUNCEMENT_DATE, d(1, 1), FieldNames.REGISTRATION_DEADLINE, d(1, 4),
                        FieldNames.PROCUREMENT_METHOD, "询比价"), "PASS"));
        m.put("3.1.1", fx(
                facts(FieldNames.ANNOUNCEMENT_DATE, d(1, 1),
                        FieldNames.FILE_ACQUISITION_START_DATE, d(1, 2)),
                facts(FieldNames.ANNOUNCEMENT_DATE, d(1, 3),
                        FieldNames.FILE_ACQUISITION_START_DATE, d(1, 2)),
                facts(FieldNames.ANNOUNCEMENT_DATE, d(1, 2),
                        FieldNames.FILE_ACQUISITION_START_DATE, d(1, 2)), "PASS"));
        m.put("3.1.3", fx(
                facts(FieldNames.CLARIFICATION_DEADLINE, d(1, 10), DocumentFacts.BID_DEADLINE, d(1, 25)),
                facts(FieldNames.CLARIFICATION_DEADLINE, d(1, 20), DocumentFacts.BID_DEADLINE, d(1, 25)),
                facts(FieldNames.CLARIFICATION_DEADLINE, d(1, 18), DocumentFacts.BID_DEADLINE, d(1, 25)), "PASS"));

        // score_arith
        m.put("1.3.3", fx(facts(FieldNames.SUBJECTIVE_SCORE_RATIO, 0.3),
                facts(FieldNames.SUBJECTIVE_SCORE_RATIO, 0.5,
                        FieldNames.DOCUMENT_TEXT, "本项目采用综合评分法。"),
                facts(FieldNames.SUBJECTIVE_SCORE_RATIO, 0.4), "PASS"));
        m.put("1.3.4", fx(
                facts(FieldNames.DEDUCTION_MAX, 5, FieldNames.DEDUCTION_ITEM_FULL_SCORE, 10),
                facts(FieldNames.DEDUCTION_MAX, 15, FieldNames.DEDUCTION_ITEM_FULL_SCORE, 10),
                facts(FieldNames.DEDUCTION_MAX, 10, FieldNames.DEDUCTION_ITEM_FULL_SCORE, 10), "PASS"));
        m.put("1.3.5", fx(
                facts(FieldNames.SCORE_SUBITEM_PREFIX + "方案", 10,
                        FieldNames.SCORE_SUBITEM_PREFIX + "服务", 20,
                        FieldNames.SCORE_ITEM_FULL_SCORE, 30),
                facts(FieldNames.SCORE_SUBITEM_PREFIX + "方案", 10,
                        FieldNames.SCORE_SUBITEM_PREFIX + "服务", 15,
                        FieldNames.SCORE_ITEM_FULL_SCORE, 30),
                facts(FieldNames.SCORE_SUBITEM_PREFIX + "方案", 15,
                        FieldNames.SCORE_SUBITEM_PREFIX + "服务", 15,
                        FieldNames.SCORE_ITEM_FULL_SCORE, 30), "PASS"));
        m.put("3.2.1", fx(facts(DocumentFacts.SCORE_TOTAL, 100),
                facts(DocumentFacts.SCORE_TOTAL, 110),
                facts(DocumentFacts.SCORE_ITEM_PREFIX + "价格分", 30,
                        DocumentFacts.SCORE_ITEM_PREFIX + "技术分", 50,
                        DocumentFacts.SCORE_ITEM_PREFIX + "商务分", 20), "PASS"));
        m.put("3.2.2", fx(
                facts(FieldNames.WEIGHT_ITEM_PREFIX + "价格", 0.3,
                        FieldNames.WEIGHT_ITEM_PREFIX + "技术", 0.5,
                        FieldNames.WEIGHT_ITEM_PREFIX + "商务", 0.2),
                facts(FieldNames.WEIGHT_ITEM_PREFIX + "价格", 0.3,
                        FieldNames.WEIGHT_ITEM_PREFIX + "技术", 0.5,
                        FieldNames.WEIGHT_ITEM_PREFIX + "商务", 0.3),
                facts(FieldNames.WEIGHT_ITEM_PREFIX + "价格", 30,
                        FieldNames.WEIGHT_ITEM_PREFIX + "技术", 50,
                        FieldNames.WEIGHT_ITEM_PREFIX + "商务", 20), "PASS"));

        // cross_field
        m.put("1.3.8", fx(
                facts(FieldNames.QUALIFICATION_ITEMS, "营业执照、安全生产许可证",
                        FieldNames.SCORING_ITEMS, "技术方案、服务承诺"),
                facts(FieldNames.QUALIFICATION_ITEMS, "营业执照、同类业绩",
                        FieldNames.SCORING_ITEMS, "同类业绩、技术方案"),
                facts(FieldNames.QUALIFICATION_ITEMS, "营业执照",
                        FieldNames.SCORING_ITEMS, "营业执照复印件完整性"), "PASS"));
        m.put("3.1.4", fx(
                facts(FieldNames.BID_DEADLINE_AT, "2026-01-30T09:30",
                        FieldNames.BID_OPENING_AT, "2026-01-30 09:30"),
                facts(FieldNames.BID_DEADLINE_AT, "2026-01-30T09:30",
                        FieldNames.BID_OPENING_AT, "2026-01-30T10:30"),
                facts(FieldNames.BID_DEADLINE_AT, "2026-01-30",
                        FieldNames.BID_OPENING_AT, "2026-01-30"), "PASS"));

        // completeness（合规=主同义词，边界=替代同义词，违规=全文无要素）
        m.put("1.1.10", compFx("供应商存在关联关系的应主动声明并回避。", generic,
                "关联供应商应提交关联声明。"));
        m.put("1.2.7", compFx("优先采购节能产品，落实绿色节能要求。", generic, "评审时环保加分2分。"));
        m.put("2.1", compFx("第一章 招标公告", generic, "投标邀请书如下。"));
        m.put("2.2", compFx("第二章 投标人须知", generic, "供应商须知如下。"));
        m.put("2.3", compFx("资格证明文件格式如下。", generic, "资信证明材料清单。"));
        m.put("2.4", compFx("技术规格书见附件。", generic, "采购需求说明如下。"));
        m.put("2.5", compFx("评标办法如下。", generic, "评审标准如下。"));
        m.put("2.6", compFx("合同条款如下。", generic, "拟签订合同文本见附件。"));
        m.put("2.7", compFx("投标文件格式见附件。", generic, "响应文件格式见附件。"));
        m.put("2.8", compFx("报价要求如下。", generic, "报价方式说明如下。"));
        m.put("2.9", compFx("保证金缴纳说明如下。", generic, "投标保证金金额为10万元。"));
        m.put("2.10", compFx("采购文件会签审批记录见附件。", generic, "审批表见附件。"));
        m.put("2.11", compFx("供应商质疑投诉渠道如下。", generic, "异议处理程序如下。"));
        m.put("2.13", compFx("投标有效期为90日。", generic, "响应有效期为90日。"));
        m.put("2.14", compFx("投标无效情形如下。", generic, "否决投标情形如下。"));
        m.put("2.15", fx(
                facts(FieldNames.PROCUREMENT_METHOD, "单一来源",
                        FieldNames.DOCUMENT_TEXT, "采用单一来源采购的理由如下。"),
                facts(FieldNames.PROCUREMENT_METHOD, "单一来源",
                        FieldNames.DOCUMENT_TEXT, generic),
                facts(FieldNames.PROCUREMENT_METHOD, "竞争性谈判",
                        FieldNames.DOCUMENT_TEXT, "采用竞争性谈判方式的说明如下。"), "PASS"));
        m.put("2.16", compFx("最高限价为100万元。", generic, "最高投标限价为100万元。"));
        m.put("2.17", compFx("廉洁纪律与回避声明如下。", generic, "廉洁承诺及利益冲突声明如下。"));
        m.put("2.18", compFx("绿色节能采购要求如下。", generic, "节能环保产品优先采购。"));
        m.put("3.1.6", compFx("质保期自验收合格之日起计算。", generic, "交付之日起计算质保期。"));
        m.put("4.3.5", compFx("交付物知识产权归属采购人。", generic, "著作权归属约定如下。"));
        m.put("4.4.6", compFx("异常低价认定标准如下。", generic, "异常低价审查程序如下。"));
        return m;
    }

    private static Fx fx(DocumentFacts pass, DocumentFacts hit, DocumentFacts boundary, String expect) {
        return new Fx(pass, hit, boundary, expect);
    }

    /** 完整性夹具：默认招标方式（适用全部 2.x 要素）。 */
    private static Fx compFx(String passText, String hitText, String boundaryText) {
        return fx(tm(passText), tm(hitText), tm(boundaryText), "PASS");
    }

    private static DocumentFacts t(String text) {
        return facts(FieldNames.DOCUMENT_TEXT, text);
    }

    private static DocumentFacts tm(String text) {
        return facts(FieldNames.DOCUMENT_TEXT, text,
                FieldNames.PROCUREMENT_METHOD, "公开招标");
    }

    private static LocalDate d(int month, int day) {
        return LocalDate.of(2026, month, day);
    }

    private static DocumentFacts facts(Object... kv) {
        DocumentFacts facts = new DocumentFacts();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            String field = (String) kv[i];
            Object v = kv[i + 1];
            if (v instanceof Number n) {
                facts.put(FactValue.num(field, new BigDecimal(n.toString()), "", 0.9, "rule",
                        field + "=" + n));
            } else if (v instanceof LocalDate date) {
                facts.put(FactValue.date(field, date, 0.9, "rule", field + "=" + date));
            } else {
                String text = String.valueOf(v);
                facts.put(new FactValue(field, text, null, null, "text", 0.9, "rule", text));
            }
        }
        return facts;
    }

    private static String summarize(List<CheckResult> results) {
        return results.stream()
                .map(r -> r.checkpointId() + "=" + r.outcome() + "/" + r.certainty())
                .collect(Collectors.joining(","));
    }

    private static void check(String name, boolean ok) {
        assertions++;
        if (!ok) {
            failures++;
            System.out.println("FAIL " + name);
        }
    }
}
