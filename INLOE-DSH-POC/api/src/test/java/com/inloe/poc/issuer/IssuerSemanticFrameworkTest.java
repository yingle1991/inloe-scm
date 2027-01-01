package com.inloe.poc.issuer;

import com.inloe.poc.issuer.engine.CheckResult;
import com.inloe.poc.issuer.semantic.MockSemanticJudge;
import com.inloe.poc.issuer.semantic.SemanticBatchPlanner;
import com.inloe.poc.issuer.semantic.SemanticFinding;
import com.inloe.poc.issuer.semantic.SemanticJudge;
import com.inloe.poc.issuer.semantic.SemanticJudgeConfig;
import com.inloe.poc.issuer.semantic.SemanticJudgeResult;
import com.inloe.poc.issuer.semantic.SemanticJudges;
import com.inloe.poc.issuer.semantic.SemanticPrompts;
import com.inloe.poc.issuer.semantic.SemanticResponseParser;
import com.inloe.poc.issuer.semantic.SemanticRule;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/**
 * B 类语义判定框架测试：27 条齐全、mock 24 条主规则命中/干净不报、
 * 去重映射与汇总派生、预筛+按组打包调用量、JSON 解析容错（含批量）、
 * disabled 未判定、假模型客户端走通真实判定路径（不调用付费模型）。
 * 无 JUnit 依赖的 main harness，断言失败退出码非 0（与现有 issuer 测试同风格）。
 */
public final class IssuerSemanticFrameworkTest {

    private static int failures = 0;

    public static void main(String[] args) {
        SemanticJudge mock = SemanticJudges.create(SemanticJudgeConfig.mock());

        // 1) mock 命中品牌型号指定
        String brandText = "核心交换机须采用指定品牌，型号为 ABC-1234X，不得以其他品牌替代。";
        SemanticJudgeResult brand = mock.judge(SemanticRule.BRAND_MODEL, List.of(brandText));
        check("mock品牌型号命中", brand.status() == SemanticJudgeResult.Status.JUDGED
                && brand.findings().size() == 1);
        check("mock证据为原文摘录", brandText.contains(brand.findings().get(0).evidenceQuote()));
        check("处置为疑似待人工确认", brand.findings().get(0).dispositionSuggestion()
                .contains("疑似待人工确认"));
        check("mock来源标注", MockSemanticJudge.SOURCE.equals(brand.source()));
        List<CheckResult> brandChecks = brand.toCheckResults();
        check("归一CheckResult为HIT+SUSPECT", brandChecks.size() == 1
                && brandChecks.get(0).outcome() == CheckResult.Outcome.HIT
                && brandChecks.get(0).certainty() == CheckResult.Certainty.SUSPECT);

        // 2) mock 命中量身定制参数（异常精确组合 + 任一不满足否决）
        String tailoredText = "设备外形尺寸须为1234.56mm，宽度须为789.12mm，高度须为345.67mm，"
                + "重量须等于98.76kg，任一参数不满足即否决投标。";
        SemanticJudgeResult tailored = mock.judge(
                SemanticRule.TAILORED_PARAMS, List.of(tailoredText));
        check("mock量身定制参数命中", tailored.findings().size() == 1
                && SemanticRule.TAILORED_PARAMS.code().equals(tailored.findings().get(0).ruleCode()));

        // 3) 无证据不报：功能指标 + 同等替代空间，两条均不报
        String cleanText = "设备性能应满足国家标准，品牌不限，或同等性能产品均可投标，"
                + "主要参数为处理能力不低于100次/秒。";
        check("无证据品牌条不报", mock.judge(SemanticRule.BRAND_MODEL, List.of(cleanText))
                .findings().isEmpty());
        check("无证据参数条不报", mock.judge(SemanticRule.TAILORED_PARAMS, List.of(cleanText))
                .findings().isEmpty());
        check("空片段不报", mock.judge(SemanticRule.BRAND_MODEL, List.of()).findings().isEmpty());

        // 4) 框架采购合理性争议降置信
        String frameworkText = "框架协议续采：须采用指定品牌，型号为 ABC-1234X。";
        SemanticJudgeResult framework = mock.judge(SemanticRule.BRAND_MODEL, List.of(frameworkText));
        check("框架争议仍报疑似但降置信", framework.findings().size() == 1
                && framework.findings().get(0).confidence() <= 0.4);

        // 5) JSON 解析容错：代码块包裹 + 前后多余文字
        String fenced = "好的，结果如下：\n```json\n{\"findings\":[{\"ruleCode\":\"1.2.1\","
                + "\"evidenceQuote\":\"须采用指定品牌\",\"reason\":\"疑似指定品牌\","
                + "\"confidence\":0.8,\"dispositionSuggestion\":\"直接判定违规\"}]}\n```\n以上。";
        List<SemanticFinding> parsed = SemanticResponseParser.parse(
                fenced, SemanticRule.BRAND_MODEL, brandText);
        check("代码块包裹可解析", parsed.size() == 1 && parsed.get(0).confidence() == 0.8);
        check("定性处置被收敛为疑似待人工确认",
                parsed.get(0).dispositionSuggestion().contains("疑似待人工确认"));

        // 6) 解析容错：字段缺失丢弃、证据非原文丢弃、编码串条丢弃、坏JSON返回空
        String missingField = "{\"findings\":[{\"ruleCode\":\"1.2.1\","
                + "\"reason\":\"缺证据\",\"confidence\":0.9}]}";
        check("字段缺失丢弃", SemanticResponseParser.parse(
                missingField, SemanticRule.BRAND_MODEL, brandText).isEmpty());
        String fakeEvidence = "{\"findings\":[{\"ruleCode\":\"1.2.1\","
                + "\"evidenceQuote\":\"原文里没有这句话\",\"reason\":\"编造证据\",\"confidence\":0.9}]}";
        check("证据非原文丢弃", SemanticResponseParser.parse(
                fakeEvidence, SemanticRule.BRAND_MODEL, brandText).isEmpty());
        String wrongRule = "{\"findings\":[{\"ruleCode\":\"1.2.5\","
                + "\"evidenceQuote\":\"须采用指定品牌\",\"reason\":\"串条\",\"confidence\":0.9}]}";
        check("编码串条丢弃", SemanticResponseParser.parse(
                wrongRule, SemanticRule.BRAND_MODEL, brandText).isEmpty());
        check("坏JSON返回空", SemanticResponseParser.parse(
                "不是JSON", SemanticRule.BRAND_MODEL, brandText).isEmpty());
        String percentConfidence = "{\"findings\":[{\"ruleCode\":\"1.2.1\","
                + "\"evidenceQuote\":\"须采用指定品牌\",\"reason\":\"百分制\",\"confidence\":80}]}";
        check("百分制置信容错", SemanticResponseParser.parse(
                percentConfidence, SemanticRule.BRAND_MODEL, brandText)
                .get(0).confidence() == 0.8);

        // 7) disabled 返回未判定（不冒充通过）
        SemanticJudge disabled = SemanticJudges.create(SemanticJudgeConfig.disabled());
        SemanticJudgeResult disabledResult = disabled.judge(
                SemanticRule.BRAND_MODEL, List.of(brandText));
        check("disabled记未判定", disabledResult.status() == SemanticJudgeResult.Status.UNJUDGED
                && disabledResult.findings().isEmpty());
        check("disabled归一为UNJUDGED+SUSPECT",
                disabledResult.toCheckResults().get(0).outcome() == CheckResult.Outcome.UNJUDGED
                        && disabledResult.toCheckResults().get(0).certainty()
                        == CheckResult.Certainty.SUSPECT);
        check("默认配置为disabled", !SemanticJudgeConfig.disabled().enabled());

        // 8) 模型配置不全记未判定；假客户端走通真实判定路径（不调付费模型）
        SemanticJudge incomplete = SemanticJudges.create(
                SemanticJudgeConfig.model(null, null, null));
        check("模型配置不全记未判定", incomplete.judge(SemanticRule.BRAND_MODEL, List.of(brandText))
                .status() == SemanticJudgeResult.Status.UNJUDGED);
        SemanticJudge fakeModel = SemanticJudges.create(
                SemanticJudgeConfig.model("fake-model", "http://localhost.invalid/v1",
                        "env:ISSUER_SEMANTIC_API_KEY"),
                prompt -> "{\"findings\":[{\"ruleCode\":\"1.2.1\","
                        + "\"evidenceQuote\":\"须采用指定品牌\",\"reason\":\"疑似指定品牌\","
                        + "\"confidence\":0.7}]}");
        SemanticJudgeResult fakeResult = fakeModel.judge(
                SemanticRule.BRAND_MODEL, List.of(brandText));
        check("假模型客户端走通判定路径", fakeResult.status() == SemanticJudgeResult.Status.JUDGED
                && fakeResult.findings().size() == 1);
        SemanticJudge failingModel = SemanticJudges.create(
                SemanticJudgeConfig.model("fake-model", "http://localhost.invalid/v1",
                        "env:ISSUER_SEMANTIC_API_KEY"),
                prompt -> {
                    throw new RuntimeException("boom");
                });
        check("模型调用失败记未判定", failingModel.judge(SemanticRule.BRAND_MODEL, List.of(brandText))
                .status() == SemanticJudgeResult.Status.UNJUDGED);

        // 9) 提示词硬约束齐全（27 条逐条）
        for (SemanticRule rule : SemanticRule.values()) {
            String prompt = SemanticPrompts.build(rule, brandText);
            check(rule.code() + "提示词含只输出JSON", prompt.contains("只输出一个 JSON"));
            check(rule.code() + "提示词含证据原文摘录", prompt.contains("原文逐字摘录"));
            check(rule.code() + "提示词含无证据不报", prompt.contains("无证据不报"));
            check(rule.code() + "提示词含争议降置信", prompt.contains("降低置信度"));
            check(rule.code() + "提示词含绝不定性", prompt.contains("绝不定性"));
            check(rule.code() + "提示词含本条编码与判定要点",
                    prompt.contains("【" + rule.code() + " ") && prompt.contains(rule.judgePoints()));
        }
        String batchPrompt = SemanticPrompts.buildBatch(
                List.of(SemanticRule.BRAND_MODEL, SemanticRule.TAILORED_PARAMS,
                        SemanticRule.NONSTANDARD_SAMPLE), brandText);
        check("批量提示词含多条编码", batchPrompt.contains("【1.2.1 ")
                && batchPrompt.contains("【1.2.5 ") && batchPrompt.contains("【1.2.3 "));
        check("批量提示词含去重指令", batchPrompt.contains("只报最贴切的一条"));
        check("批量提示词不含映射条", !batchPrompt.contains("【4.1.1 "));

        // 10) B 类 27 条齐全：标注表 26 条 + 公平竞争 5.12，24 主 + 2 映射 + 1 汇总
        Set<String> expectedCodes = Set.of(
                "1.1.3", "1.2.1", "1.2.3", "1.2.5", "1.2.6", "1.3.1", "1.3.2", "1.3.6",
                "1.3.7", "1.4.3", "1.4.4", "1.4.5", "1.4.6", "3.2.3", "3.3.1", "3.3.2",
                "3.3.3", "3.3.4", "3.3.5", "3.4.5", "4.1.1", "4.1.4", "4.1.5", "4.3.1",
                "4.3.2", "4.3.3", "5.12");
        check("B类共27条", SemanticRule.values().length == 27);
        check("27条编码与标注表+5.12一致", java.util.Arrays.stream(SemanticRule.values())
                .map(SemanticRule::code).collect(Collectors.toSet()).equals(expectedCodes));
        check("主规则24条", SemanticRule.primaryRules().size() == 24);
        check("映射条2条", SemanticRule.mappedRules().size() == 2);
        check("4.1.1映射至1.2.1", "1.2.1".equals(SemanticRule.byCode("4.1.1").mappedToCode()));
        check("4.1.4映射至1.2.3", "1.2.3".equals(SemanticRule.byCode("4.1.4").mappedToCode()));
        check("1.2.6为汇总条", SemanticRule.byCode("1.2.6").isSummaryOnly());
        for (SemanticRule rule : SemanticRule.primaryRules()) {
            check(rule.code() + "判定要点与预筛词非空",
                    !rule.judgePoints().isBlank() && !rule.prescreenKeywords().isEmpty());
        }

        // 11) mock 其余 22 条主规则逐条命中样本；干净文本 24 条全不报
        Map<String, String> mockSamples = Map.ofEntries(
                Map.entry("1.1.3", "投标人须具备与本项目无关的冷门资质认证。"),
                Map.entry("4.1.5", "须提供某行业协会颁发的认证证书。"),
                Map.entry("1.2.3", "投标人须按本项目要求提供定制样品。"),
                Map.entry("1.3.1", "本项目为通用货物采购，采用综合评分法评标。"),
                Map.entry("1.3.2", "价格分按报价越高得分越高计算。"),
                Map.entry("1.3.6", "成立年限每满一年加1分。"),
                Map.entry("1.3.7", "技术方案由评委酌情给分，无量化标准。"),
                Map.entry("1.4.3", "采用竞争性谈判方式，适用情形未说明。"),
                Map.entry("1.4.4", "本项目采用单一来源采购，未论证唯一性。"),
                Map.entry("1.4.5", "本项目直接采购，适用理由未说明。"),
                Map.entry("1.4.6", "采用询比价方式，但潜在供应商不足。"),
                Map.entry("3.2.3", "价格分公式与评标办法文字描述不一致。"),
                Map.entry("3.3.1", "资格要求业绩金额高于评分标准满分档。"),
                Map.entry("3.3.2", "评分细则未覆盖核心技术参数。"),
                Map.entry("3.3.3", "合同付款比例与招标文件不一致。"),
                Map.entry("3.3.4", "附件模板与正文不一致。"),
                Map.entry("3.3.5", "技术需求超出项目范围，新增无关系统。"),
                Map.entry("3.4.5", "人员配置与工作量明显不匹配。"),
                Map.entry("4.3.1", "验收以甲方满意为准。"),
                Map.entry("4.3.2", "甲方可无条件变更需求且不予补偿。"),
                Map.entry("4.3.3", "仅约定乙方违约责任，甲方责任未约定。"),
                Map.entry("5.12", "信用评价按所在地区区别对待，本地企业信用加分，外地企业信用扣分。"));
        check("mock样本覆盖其余22条", mockSamples.size() == 22);
        for (Map.Entry<String, String> e : mockSamples.entrySet()) {
            SemanticJudgeResult r = mock.judge(SemanticRule.byCode(e.getKey()), List.of(e.getValue()));
            check("mock命中" + e.getKey(), r.findings().size() == 1
                    && e.getKey().equals(r.findings().get(0).ruleCode())
                    && e.getValue().contains(r.findings().get(0).evidenceQuote()));
        }
        for (SemanticRule rule : SemanticRule.primaryRules()) {
            check("干净文本mock不报" + rule.code(),
                    mock.judge(rule, List.of(cleanText)).findings().isEmpty());
        }

        // 11b) 5.12 反例：统一信用标准不报；C 类预警目录 20 条逐条有缺失数据与人工动作
        check("5.12统一信用标准不报", mock.judge(SemanticRule.CREDIT_EVALUATION_DISCRIMINATION,
                List.of("信用评价标准对所有投标人统一适用，依法依规实施失信惩戒。"))
                .findings().isEmpty());
        check("5.12预筛命中信用条款", SemanticRule.CREDIT_EVALUATION_DISCRIMINATION
                .prescreenHit("投标人信用等级按注册地分别评定。"));
        check("C类预警目录20条", ExternalDataWarnings.size() == 20);
        check("C类预警原因明示未判定不等于通过",
                ExternalDataWarnings.reason("4.2.2", "最高限价低于市场价")
                        .contains("未判定-需外部数据预警")
                        && ExternalDataWarnings.reason("4.2.2", "最高限价低于市场价")
                                .contains("市场价格调研")
                        && ExternalDataWarnings.reason("4.2.2", "最高限价低于市场价")
                                .contains("不等于通过"));

        // 12) 去重与汇总：judgeAll 27 条、映射条 NA 不双报、汇总派生
        List<SemanticJudgeResult> all = mock.judgeAll(List.of(brandText, tailoredText));
        check("judgeAll返回27条", all.size() == 27);
        Map<String, SemanticJudgeResult> byCode = all.stream()
                .collect(Collectors.toMap(r -> r.rule().code(), r -> r));
        check("4.1.1映射占位不双报", byCode.get("4.1.1").status()
                == SemanticJudgeResult.Status.MAPPED
                && byCode.get("4.1.1").findings().isEmpty()
                && byCode.get("4.1.1").toCheckResults().get(0).outcome() == CheckResult.Outcome.NA);
        check("4.1.4映射占位", byCode.get("4.1.4").status() == SemanticJudgeResult.Status.MAPPED);
        check("1.2.1与1.2.5双命中触发1.2.6汇总", byCode.get("1.2.6").findings().size() == 1
                && byCode.get("1.2.6").findings().get(0).confidence() <= 0.6);
        Map<String, SemanticJudgeResult> singleHit = mock.judgeAll(List.of(brandText)).stream()
                .collect(Collectors.toMap(r -> r.rule().code(), r -> r));
        check("单条倾向命中不触发汇总", singleHit.get("1.2.6").findings().isEmpty()
                && singleHit.get("1.2.6").status() == SemanticJudgeResult.Status.JUDGED);
        check("映射条单独调用返回映射占位", mock.judge(SemanticRule.byCode("4.1.1"),
                List.of(brandText)).status() == SemanticJudgeResult.Status.MAPPED);
        check("汇总条单独调用记未判定", mock.judge(SemanticRule.byCode("1.2.6"),
                List.of(brandText)).status() == SemanticJudgeResult.Status.UNJUDGED);
        List<SemanticJudgeResult> disabledAll = disabled.judgeAll(List.of(brandText));
        check("disabled judgeAll 27条且主规则全未判定", disabledAll.size() == 27
                && disabledAll.stream().filter(r -> r.rule().isPrimary())
                        .allMatch(r -> r.status() == SemanticJudgeResult.Status.UNJUDGED)
                && disabledAll.stream().filter(r -> r.rule().isMapped())
                        .allMatch(r -> r.status() == SemanticJudgeResult.Status.MAPPED));

        // 13) 预筛+打包规划：无关片段零调用、相关组才打包、单批字数封顶
        SemanticBatchPlanner.Plan irrelevant = SemanticBatchPlanner.planAll(
                List.of("今天天气晴朗，适合散步。", "会议纪要：下周一开例会。"));
        check("无关片段预筛零批次", irrelevant.batches().isEmpty()
                && irrelevant.skippedGroups().size() == 6);
        SemanticBatchPlanner.Plan relevant = SemanticBatchPlanner.planAll(
                List.of(brandText, "验收以甲方满意为准。", "今天天气晴朗。"));
        check("相关片段只打包需求与履约组", relevant.batches().size() == 2
                && relevant.batches().stream().map(b -> b.group()).collect(Collectors.toSet())
                        .equals(Set.of(SemanticRule.Group.DEMAND, SemanticRule.Group.RISK)));
        check("需求组一批含3条主规则", relevant.batches().stream()
                .filter(b -> b.group() == SemanticRule.Group.DEMAND)
                .allMatch(b -> b.rules().size() == 3));
        String longSeg = "验收标准说明。" + "填".repeat(2990);
        SemanticBatchPlanner.Plan capped = SemanticBatchPlanner.planAll(
                List.of(longSeg, longSeg, longSeg, longSeg));
        check("候选片段分批且单批不超上限", capped.batches().size() == 2
                && capped.batches().stream()
                        .allMatch(b -> b.text().length() <= SemanticBatchPlanner.MAX_BATCH_CHARS));

        // 14) 假模型 judgeAll：调用次数=批次数（远小于24×段数），映射条自报被丢弃
        AtomicInteger calls = new AtomicInteger();
        SemanticJudge batchModel = SemanticJudges.create(
                SemanticJudgeConfig.model("fake-model", "http://localhost.invalid/v1",
                        "env:ISSUER_SEMANTIC_API_KEY"),
                prompt -> {
                    calls.incrementAndGet();
                    if (prompt.contains("独立复核员")) {
                        return "{\"reviews\":[{\"index\":0,\"agree\":true,\"confidence\":0.8}]}";
                    }
                    if (prompt.contains("【1.2.1 ")) {
                        return "{\"findings\":["
                                + "{\"ruleCode\":\"1.2.1\",\"evidenceQuote\":\"须采用指定品牌\","
                                + "\"reason\":\"疑似指定品牌\",\"confidence\":0.8},"
                                + "{\"ruleCode\":\"4.1.1\",\"evidenceQuote\":\"须采用指定品牌\","
                                + "\"reason\":\"映射条自报应丢弃\",\"confidence\":0.8}]}";
                    }
                    return "{\"findings\":[{\"ruleCode\":\"4.3.1\","
                            + "\"evidenceQuote\":\"验收以甲方满意为准\","
                            + "\"reason\":\"疑似验收标准模糊\",\"confidence\":0.7}]}";
                });
        List<SemanticJudgeResult> batchAll = batchModel.judgeAll(
                List.of(brandText, "验收以甲方满意为准。", "今天天气晴朗。"));
        check("批量调用=批次2+双模型复核2", calls.get() == 4 && calls.get() < 23 * 3);
        Map<String, SemanticJudgeResult> batchByCode = batchAll.stream()
                .collect(Collectors.toMap(r -> r.rule().code(), r -> r));
        check("批量judgeAll返回27条", batchAll.size() == 27);
        check("批量1.2.1命中", batchByCode.get("1.2.1").findings().size() == 1);
        check("批量4.3.1命中", batchByCode.get("4.3.1").findings().size() == 1);
        check("模型自报映射条被丢弃不双报", batchByCode.get("4.1.1").status()
                == SemanticJudgeResult.Status.MAPPED
                && batchByCode.get("4.1.1").findings().isEmpty());
        check("预筛未召回组记已判定并明示口径", batchByCode.get("1.4.4").status()
                == SemanticJudgeResult.Status.JUDGED
                && batchByCode.get("1.4.4").findings().isEmpty()
                && batchByCode.get("1.4.4").message().contains("预筛未召回"));
        check("批量单倾向命中不触发汇总", batchByCode.get("1.2.6").findings().isEmpty());

        // 15) 批量解析兼容：多条分条、串条/假证据丢弃
        String batchJson = "{\"findings\":["
                + "{\"ruleCode\":\"1.2.1\",\"evidenceQuote\":\"须采用指定品牌\","
                + "\"reason\":\"疑似\",\"confidence\":0.8},"
                + "{\"ruleCode\":\"1.2.5\",\"evidenceQuote\":\"须采用指定品牌\","
                + "\"reason\":\"疑似\",\"confidence\":0.6},"
                + "{\"ruleCode\":\"9.9.9\",\"evidenceQuote\":\"须采用指定品牌\","
                + "\"reason\":\"串条\",\"confidence\":0.9},"
                + "{\"ruleCode\":\"1.2.3\",\"evidenceQuote\":\"原文没有这句\","
                + "\"reason\":\"假证据\",\"confidence\":0.9}]}";
        List<SemanticFinding> batchParsed = SemanticResponseParser.parseBatch(batchJson,
                List.of(SemanticRule.BRAND_MODEL, SemanticRule.TAILORED_PARAMS,
                        SemanticRule.NONSTANDARD_SAMPLE), brandText);
        check("批量解析保留2条丢弃串条与假证据", batchParsed.size() == 2);

        // 16) 组失败隔离：履约组调用失败只影响该组，需求组照常判定
        SemanticJudge groupFailModel = SemanticJudges.create(
                SemanticJudgeConfig.model("fake-model", "http://localhost.invalid/v1",
                        "env:ISSUER_SEMANTIC_API_KEY"),
                prompt -> {
                    if (prompt.contains("【4.3.1 ")) {
                        throw new RuntimeException("boom");
                    }
                    return "{\"findings\":[{\"ruleCode\":\"1.2.1\","
                            + "\"evidenceQuote\":\"须采用指定品牌\",\"reason\":\"疑似\","
                            + "\"confidence\":0.8}]}";
                });
        Map<String, SemanticJudgeResult> groupFail = groupFailModel
                .judgeAll(List.of(brandText, "验收以甲方满意为准。")).stream()
                .collect(Collectors.toMap(r -> r.rule().code(), r -> r));
        check("失败组整组未判定", groupFail.get("4.3.1").status()
                == SemanticJudgeResult.Status.UNJUDGED
                && groupFail.get("4.3.2").status() == SemanticJudgeResult.Status.UNJUDGED);
        check("其他组不受失败影响", groupFail.get("1.2.1").findings().size() == 1);

        if (failures > 0) {
            System.out.println("SEMANTIC FRAMEWORK TEST FAILED: " + failures + " 项断言失败");
            System.exit(1);
        }
        System.out.println("SEMANTIC FRAMEWORK TEST OK: 全部断言通过");
    }

    private static void check(String name, boolean ok) {
        if (!ok) {
            failures++;
            System.out.println("FAIL " + name);
        }
    }
}
