package com.inloe.poc.issuer;

import com.inloe.poc.issuer.engine.CheckResult;
import com.inloe.poc.issuer.semantic.MockSemanticJudge;
import com.inloe.poc.issuer.semantic.SemanticFinding;
import com.inloe.poc.issuer.semantic.SemanticJudge;
import com.inloe.poc.issuer.semantic.SemanticJudgeConfig;
import com.inloe.poc.issuer.semantic.SemanticJudgeResult;
import com.inloe.poc.issuer.semantic.SemanticJudges;
import com.inloe.poc.issuer.semantic.SemanticPrompts;
import com.inloe.poc.issuer.semantic.SemanticResponseParser;
import com.inloe.poc.issuer.semantic.SemanticRule;
import java.util.List;

/**
 * B 类语义判定框架测试：mock 两条命中、无证据不报、JSON 解析容错、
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

        // 9) 提示词硬约束齐全（两条）
        for (SemanticRule rule : SemanticRule.values()) {
            String prompt = SemanticPrompts.build(rule, brandText);
            check(rule.code() + "提示词含只输出JSON", prompt.contains("只输出一个 JSON"));
            check(rule.code() + "提示词含证据原文摘录", prompt.contains("原文逐字摘录"));
            check(rule.code() + "提示词含无证据不报", prompt.contains("无证据不报"));
            check(rule.code() + "提示词含争议降置信", prompt.contains("降低置信度"));
            check(rule.code() + "提示词含绝不定性", prompt.contains("绝不定性"));
        }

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
