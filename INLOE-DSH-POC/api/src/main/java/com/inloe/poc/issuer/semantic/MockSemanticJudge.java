package com.inloe.poc.issuer.semantic;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 确定性 mock 语义判定（标注 mock，仅供框架验证，不产生模型费用，
 * 结果不得当作真实语义判定结论对外使用）。
 * 基于关键词/型号模式：品牌型号指定、量身定制参数两条。
 * 与真实模型共用同一输出契约：证据原文摘录、无证据不报、只报疑似；
 * 框架采购/兼容等合理性争议出现时降置信；有同等替代空间时不报品牌条。
 */
public final class MockSemanticJudge implements SemanticJudge {

    public static final String SOURCE = "mock";

    private static final Pattern SENTENCE = Pattern.compile("[^。；;\\n]+[。；;]?");
    private static final Pattern BRAND_DESIGNATED = Pattern.compile(
            "(指定|须采用|必须采用|仅限|限定|须为|采用).{0,16}(品牌|型号|原厂)"
                    + "|(品牌|型号)\\s*[:：]\\s*[^，。；;]{2,}"
                    + "|不得以其他品牌|其他品牌不得|不接受其他品牌");
    private static final Pattern MODEL_CODE = Pattern.compile(
            "型号\\s*(?:为|[:：])?\\s*[A-Za-z]{1,}[A-Za-z0-9]*[-_][A-Za-z0-9-]{2,}");
    private static final Pattern TAILORED_EXCLUSIVE = Pattern.compile(
            "(独家|专有|专利)(技术|接口|协议|参数|算法)?"
                    + "|仅.{0,8}(一家|一个品牌|特定供应商).{0,8}(满足|具备)");
    private static final Pattern TAILORED_ALL_OR_REJECT = Pattern.compile(
            "(全部参数|所有参数|各项参数).{0,20}(同时满足|缺一不可)"
                    + "|任一(参数)?不满足.{0,12}(否决|废标|无效|取消)");
    private static final Pattern PRECISE_PARAM = Pattern.compile(
            "\\d+\\.\\d{2,}\\s*(mm|毫米|cm|厘米|kg|千克|MHz|GHz|dB|rpm|%)");
    private static final List<String> EQUAL_ALTERNATIVE =
            List.of("或同等", "或相当于", "同等品牌", "同等性能", "品牌不限", "不限品牌");
    private static final List<String> REASONABLE_DISPUTE =
            List.of("框架协议", "框架采购", "原有系统兼容", "系统兼容", "备品备件", "应急采购", "续采");

    @Override
    public SemanticJudgeResult judge(SemanticRule rule, List<String> segments) {
        Map<String, SemanticFinding> byEvidence = new LinkedHashMap<>();
        if (segments != null) {
            for (String segment : segments) {
                if (segment == null || segment.isBlank()) {
                    continue;
                }
                for (String sentence : sentences(segment)) {
                    SemanticFinding finding = switch (rule) {
                        case BRAND_MODEL -> brandFinding(sentence);
                        case TAILORED_PARAMS -> tailoredFinding(sentence);
                    };
                    if (finding != null) {
                        byEvidence.putIfAbsent(finding.evidenceQuote(), finding);
                    }
                }
            }
        }
        return SemanticJudgeResult.judged(rule, new ArrayList<>(byEvidence.values()), SOURCE);
    }

    private SemanticFinding brandFinding(String sentence) {
        boolean designated = BRAND_DESIGNATED.matcher(sentence).find();
        boolean modelCode = MODEL_CODE.matcher(sentence).find();
        if (!designated && !modelCode) {
            return null;
        }
        if (containsAny(sentence, EQUAL_ALTERNATIVE)) {
            return null; // 保留同等替代空间，不报
        }
        double confidence = designated && modelCode ? 0.85 : designated ? 0.75 : 0.55;
        String reason = "[mock] 出现品牌/型号指定措辞，疑似指定品牌型号且未见同等替代空间，需人工核对";
        if (containsAny(sentence, REASONABLE_DISPUTE)) {
            confidence = Math.min(confidence, 0.4);
            reason += "；存在框架采购/兼容等合理性争议，置信度已降低";
        }
        return new SemanticFinding(SemanticRule.BRAND_MODEL.code(), sentence.trim(),
                reason, confidence, null);
    }

    private SemanticFinding tailoredFinding(String sentence) {
        boolean exclusive = TAILORED_EXCLUSIVE.matcher(sentence).find();
        boolean allOrReject = TAILORED_ALL_OR_REJECT.matcher(sentence).find();
        int preciseCount = 0;
        Matcher m = PRECISE_PARAM.matcher(sentence);
        while (m.find()) {
            preciseCount++;
        }
        boolean preciseCombo = preciseCount >= 3
                && (sentence.contains("须") || sentence.contains("必须")
                || sentence.contains("等于") || allOrReject);
        if (!exclusive && !allOrReject && !preciseCombo) {
            return null;
        }
        double confidence = exclusive ? 0.75 : preciseCombo && allOrReject ? 0.7 : 0.6;
        String reason = "[mock] 参数呈独家化/异常精确组合/全满足才有效特征，疑似量身定制参数，需人工核对技术必要性";
        if (containsAny(sentence, REASONABLE_DISPUTE)) {
            confidence = Math.min(confidence, 0.4);
            reason += "；存在框架采购/兼容等合理性争议，置信度已降低";
        }
        return new SemanticFinding(SemanticRule.TAILORED_PARAMS.code(), sentence.trim(),
                reason, confidence, null);
    }

    private static List<String> sentences(String segment) {
        List<String> out = new ArrayList<>();
        Matcher m = SENTENCE.matcher(segment);
        while (m.find()) {
            String s = m.group().trim();
            if (!s.isBlank()) {
                out.add(s);
            }
        }
        return out;
    }

    private static boolean containsAny(String text, List<String> words) {
        return words.stream().anyMatch(text::contains);
    }
}
