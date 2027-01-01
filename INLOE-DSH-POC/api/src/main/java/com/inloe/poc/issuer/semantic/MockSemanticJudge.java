package com.inloe.poc.issuer.semantic;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 确定性 mock 语义判定（标注 mock，仅供框架验证，不产生模型费用，
 * 结果不得当作真实语义判定结论对外使用）。
 * 覆盖全部 24 条主规则：品牌型号/量身定制为专用模式，其余为表驱动
 * 关键词模式（每条至少一个可命中的确定性模式，真实判定归模型）。
 * 映射条/汇总条走 SemanticJudge 统一去重口径，不独立判定。
 * 与真实模型共用同一输出契约：证据原文摘录、无证据不报、只报疑似；
 * 框架采购/兼容等合理性争议出现时降置信；有同等替代空间时不报品牌条。
 */
public final class MockSemanticJudge implements SemanticJudge {

    public static final String SOURCE = "mock";

    private record MockPattern(Pattern pattern, String reason, double confidence) {
    }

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

    /** 其余 22 条主规则的确定性 mock 模式（窄模式：宁可漏报不误报干净文本）。 */
    private static final Map<SemanticRule, MockPattern> PATTERNS = buildPatterns();

    private static Map<SemanticRule, MockPattern> buildPatterns() {
        Map<SemanticRule, MockPattern> m = new EnumMap<>(SemanticRule.class);
        put(m, SemanticRule.IRRELEVANT_QUALIFICATION,
                "无关.{0,10}(资质|认证|许可)|(资质|认证).{0,10}无关|已取消.{0,10}(许可|资质)|冷门资质",
                "出现无关/冷门/已取消资质措辞，疑似资质与项目履约无直接关联，需人工核对", 0.6);
        put(m, SemanticRule.SPECIFIC_ORG_CERTIFICATION,
                "(协会|学会|特定机构).{0,16}(认证|证书)|非国家通用认可",
                "出现协会/特定机构认证要求，疑似非国家通用认可认证，需人工核对名录", 0.6);
        put(m, SemanticRule.NONSTANDARD_SAMPLE,
                "定制样品|按.{0,12}定制.{0,8}样品|样品须.{0,10}定制|演示.{0,16}与履约无关|无关演示",
                "出现定制样品/无关演示要求，疑似非标样品或不必要演示，需人工核对必要性", 0.65);
        put(m, SemanticRule.EVALUATION_METHOD,
                "通用.{0,24}综合评分|复杂.{0,24}最低评标价",
                "评标方法与项目通用/复杂性质疑似不匹配，需人工核对界定口径", 0.55);
        put(m, SemanticRule.PRICE_FORMULA_ILLEGAL,
                "价格分.{0,30}(报价越高|最高价.{0,8}满分|与报价成正比)|报价越高.{0,8}得分越高",
                "价格分疑似未采用低价优先计算，需人工核对公式", 0.7);
        put(m, SemanticRule.IRRELEVANT_SCORING_FACTOR,
                "(成立年限|员工人数|纳税额|缴税|注册地).{0,16}(加分|得分|分)",
                "出现成立年限/人数/缴税等疑似无关评分因素，需人工核对与履约的关联", 0.65);
        put(m, SemanticRule.UNQUANTIFIED_SCORE,
                "(酌情|视情况|综合考虑).{0,12}给分|无量化标准|仅定性评分|定性描述.{0,10}无量化",
                "评分疑似仅定性描述无量化标准，需人工核对评分细则全文", 0.6);
        put(m, SemanticRule.CREDIT_EVALUATION_DISCRIMINATION,
                "信用(评价|分|等级).{0,30}(本地|外地|注册地|属地|国有|民营|所有制).{0,20}(加分|扣分|上调|下调|区别|不同|额外|优先)"
                        + "|(本地|国有).{0,16}信用.{0,16}(加分|上调|优先)"
                        + "|(外地|民营).{0,16}信用.{0,16}(扣分|下调|额外|担保)",
                "信用评价疑似按地区/所有制区别对待，需人工核对评价标准与依据", 0.7);
        put(m, SemanticRule.NEGOTIATION_METHOD,
                "(竞争性谈判|竞争性磋商|谈判采购).{0,30}(未说明|不明确|无理由|理由不充分|不符合适用情形)",
                "谈判/磋商适用理由疑似缺失或不充分，需人工核对企业采购管理制度", 0.5);
        put(m, SemanticRule.SINGLE_SOURCE_METHOD,
                "单一来源.{0,30}(未论证|未履行|未说明|无唯一|理由不充分|不符合适用情形)",
                "单一来源疑似未论证/未履行决策程序，需人工核对论证记录", 0.55);
        put(m, SemanticRule.DIRECT_PURCHASE_METHOD,
                "(直接采购|直采).{0,30}(未说明|不明确|无理由|理由不充分|不符合适用情形)",
                "直接采购适用理由疑似缺失或不充分，需人工核对企业采购管理制度", 0.5);
        put(m, SemanticRule.INQUIRY_METHOD,
                "(询比价|竞价|询价).{0,30}(供应商不足|仅一家|非标准化|价格不透明|条件不满足)",
                "询比价/竞价适用条件疑似不满足，需人工核对标准化与供应商数量", 0.5);
        put(m, SemanticRule.PRICE_FORMULA_INCONSISTENT,
                "公式与.{0,16}(文字)?描述不一致|描述与.{0,16}公式不一致|价格公式.{0,16}不一致",
                "价格公式与文字描述疑似不一致，需人工对照核对", 0.65);
        put(m, SemanticRule.QUALIFICATION_ABOVE_SCORING,
                "资格.{0,20}高于.{0,16}评分|资格门槛高于评分",
                "资格要求疑似高于评分标准相关指标，需人工对照核对", 0.6);
        put(m, SemanticRule.SCORING_NOT_COVER_TECH,
                "评分细则未覆盖|核心(技术)?参数.{0,16}未纳入评分|评分.{0,16}未覆盖.{0,10}参数",
                "评分细则疑似未覆盖核心技术参数，需人工对照核对", 0.6);
        put(m, SemanticRule.CONTRACT_DEVIATES,
                "合同.{0,24}(背离|与招标文件不一致)|付款比例.{0,16}不一致",
                "合同条款疑似与招标文件实质性背离，需人工对照核对", 0.65);
        put(m, SemanticRule.ATTACHMENT_INCONSISTENT,
                "附件.{0,24}(与正文不一致|不一致)",
                "附件模板疑似与正文要求不一致，需人工对照核对", 0.6);
        put(m, SemanticRule.DEMAND_BEYOND_SCOPE,
                "技术需求.{0,20}(超出|偏离).{0,12}(项目)?范围|需求超出项目范围",
                "技术需求疑似超出或偏离项目范围，需人工对照核对", 0.6);
        put(m, SemanticRule.STAFFING_MISMATCH,
                "人员配置与工作量.{0,10}不匹配|人员数量.{0,16}明显不匹配|须配备\\d{3,}名",
                "人员配置疑似与项目规模/工作量明显不匹配，需人工核对（无量化阈值）", 0.5);
        put(m, SemanticRule.VAGUE_ACCEPTANCE,
                "验收.{0,28}(满意为准|主观|酌情|无量化|运行良好即可)",
                "验收标准疑似主观模糊无量化指标，需人工核对全文验收条款", 0.65);
        put(m, SemanticRule.UNLIMITED_CHANGE,
                "(甲方|采购人).{0,24}(无条件变更|无限变更|有权变更).{0,32}(不予补偿|无补偿|乙方承担)|无限变更无补偿",
                "疑似甲方可无条件变更且无补偿机制，需人工核对变更条款", 0.65);
        put(m, SemanticRule.ONE_SIDED_BREACH,
                "仅(约定)?乙方.{0,16}违约|乙方违约责任.{0,24}甲方.{0,12}(未约定|无责任|缺失)",
                "违约责任疑似仅约定乙方、甲方责任缺失，需人工核对全文", 0.6);
        return Map.copyOf(m);
    }

    private static void put(Map<SemanticRule, MockPattern> m, SemanticRule rule,
            String regex, String reason, double confidence) {
        m.put(rule, new MockPattern(Pattern.compile(regex), reason, confidence));
    }

    @Override
    public SemanticJudgeResult judge(SemanticRule rule, List<String> segments) {
        SemanticJudgeResult nonPrimary = SemanticJudge.nonPrimaryResult(rule, SOURCE);
        if (nonPrimary != null) {
            return nonPrimary;
        }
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
                        default -> patternFinding(rule, sentence);
                    };
                    if (finding != null) {
                        byEvidence.putIfAbsent(finding.evidenceQuote(), finding);
                    }
                }
            }
        }
        return SemanticJudgeResult.judged(rule, new ArrayList<>(byEvidence.values()), SOURCE);
    }

    private SemanticFinding patternFinding(SemanticRule rule, String sentence) {
        MockPattern p = PATTERNS.get(rule);
        if (p == null || !p.pattern().matcher(sentence).find()) {
            return null;
        }
        double confidence = p.confidence();
        String reason = "[mock] " + p.reason();
        if (containsAny(sentence, REASONABLE_DISPUTE)) {
            confidence = Math.min(confidence, 0.4);
            reason += "；存在框架采购/兼容等合理性争议，置信度已降低";
        }
        return new SemanticFinding(rule.code(), sentence.trim(), reason, confidence, null);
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
