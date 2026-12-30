package com.inloe.poc.issuer.semantic;

import java.util.List;

/**
 * B 类 26 条规则的提示词组装。通用硬约束不变（单条与批量共用）：
 * 只输出 JSON、证据必须原文摘录、无证据不报、只报疑似绝不定性、
 * 合理性争议降置信。每条规则的判定要点在 SemanticRule.judgePoints，
 * 源自标注表判定点简述与去重分工备注。
 *
 * <p>批量模式（buildBatch）：同组多条规则一次调用，模型按 ruleCode
 * 分条输出；同一证据只报最贴切的一条，映射条/汇总条不进批量规则集
 * （去重在代码层，见 SemanticRule/SemanticJudge.assembleAll）。
 */
public final class SemanticPrompts {

    private SemanticPrompts() {
    }

    private static final String COMMON = """
            你是采购文件事前审查的语义判定助手，只负责提示疑似，不作违规认定。
            硬性要求：
            1. 只输出一个 JSON 对象，不要输出任何解释、Markdown 代码块或多余文字。
            2. 输出格式：{"findings":[{"ruleCode":"规则编码","evidenceQuote":"证据原文摘录","reason":"疑似理由","confidence":0.0,"dispositionSuggestion":"疑似待人工确认"}]}
            3. evidenceQuote 必须是下方文档片段中的原文逐字摘录，不得改写、拼接或概括；找不到原文证据就不要报该条。
            4. 无证据不报：没有明确疑似时输出 {"findings":[]}，不得为了凑数编造。
            5. 只报疑似、绝不定性：reason 中不得出现"构成违规""违法"等定性结论，只能说明为何疑似、需人工核对什么。
            6. confidence 取 [0,1]：证据直接且无合理性解释时可较高；若存在框架协议续采、原有系统兼容、备品备件配套、应急采购等合理性争议，必须降低置信度（一般不高于 0.4）并在 reason 中写明争议点。
            7. 同一证据不要重复上报；多条规则都沾边时只报最贴切的一条，不要同一证据在多条规则下重复出现。
            8. 涉及企业采购管理制度适用情形、资质/认证名录等片段外依据时，不得臆造条文或名录内容，只能就片段内理由是否缺失、明显不充分或自相矛盾提示疑似并降置信。
            """;

    /** 组装单条规则 + 单个文档片段的完整提示词（兼容既有调用）。 */
    public static String build(SemanticRule rule, String segment) {
        return buildBatch(List.of(rule), segment);
    }

    /** 组装同组多条规则 + 一批候选片段的完整提示词（一次调用判定多条）。 */
    public static String buildBatch(List<SemanticRule> rules, String segment) {
        StringBuilder sb = new StringBuilder(COMMON);
        sb.append("\n本次需判定的规则共 ").append(rules.size())
                .append(" 条，findings 中 ruleCode 只能取下列编码，逐条按各自判定要点判定，")
                .append("无疑似的规则不要出现在 findings 中：\n");
        for (SemanticRule rule : rules) {
            sb.append("\n【").append(rule.code()).append(" ").append(rule.ruleName())
                    .append("】").append(rule.judgePoints()).append("\n");
        }
        sb.append("\n文档片段（证据只能摘录自以下原文，片段分隔标记不是原文内容）：\n<<<\n")
                .append(segment == null ? "" : segment)
                .append("\n>>>\n");
        return sb.toString();
    }
}
