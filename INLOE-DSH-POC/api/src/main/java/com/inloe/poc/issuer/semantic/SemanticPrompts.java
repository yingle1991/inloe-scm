package com.inloe.poc.issuer.semantic;

/**
 * B 类两条规则的提示词模板。硬约束（两条通用）：
 * 只输出 JSON、证据必须原文摘录、无证据不报、只报疑似绝不定性、
 * 框架采购等合理性存在争议时降置信并说明争议点。
 */
public final class SemanticPrompts {

    private SemanticPrompts() {
    }

    private static final String COMMON = """
            你是采购文件事前审查的语义判定助手，只负责提示疑似，不作违规认定。
            硬性要求：
            1. 只输出一个 JSON 对象，不要输出任何解释、Markdown 代码块或多余文字。
            2. 输出格式：{"findings":[{"ruleCode":"%s","evidenceQuote":"证据原文摘录","reason":"疑似理由","confidence":0.0,"dispositionSuggestion":"疑似待人工确认"}]}
            3. evidenceQuote 必须是下方文档片段中的原文逐字摘录，不得改写、拼接或概括；找不到原文证据就不要报该条。
            4. 无证据不报：没有明确疑似时输出 {"findings":[]}，不得为了凑数编造。
            5. 只报疑似、绝不定性：reason 中不得出现"构成违规""违法"等定性结论，只能说明为何疑似、需人工核对什么。
            6. confidence 取 [0,1]：证据直接且无合理性解释时可较高；若存在框架协议续采、原有系统兼容、备品备件配套、应急采购等合理性争议，必须降低置信度（一般不高于 0.4）并在 reason 中写明争议点。
            7. 同一证据不要重复上报。
            """;

    private static final String BRAND_MODEL = """
            本条规则：品牌型号指定（%s）。
            判定要点：文件是否指定特定品牌、型号、产地、原厂或特定供应商产品，
            且未保留"或同等""或相当于"等替代空间；仅描述功能性能指标、
            或明确品牌不限/同等产品可投标的，不报。出现具体品牌名或型号编码
            并伴随"须采用/指定/仅限/不得替代"等限定措辞时，疑似程度较高；
            仅在参数表中列参考品牌且允许同等替代的，降置信或不报。
            """;

    private static final String TAILORED_PARAMS = """
            本条规则：量身定制参数（%s）。
            判定要点：技术参数组合是否异常精确（如多项参数精确到小数点后多位
            且要求完全一致）、独家化（如独家/专有/专利技术、专有接口协议），
            或多项参数须同时满足、任一不满足即否决，疑似按特定供应商产品设定。
            仅为常规功能性能要求、引用国家/行业标准参数、或参数为区间下限
            （不低于/不高于）的，不报；参数精确但有明确技术必要性说明的，降置信。
            """;

    /** 组装单条规则 + 单个文档片段的完整提示词。 */
    public static String build(SemanticRule rule, String segment) {
        String rulePart = switch (rule) {
            case BRAND_MODEL -> BRAND_MODEL.formatted(rule.code());
            case TAILORED_PARAMS -> TAILORED_PARAMS.formatted(rule.code());
        };
        return COMMON.formatted(rule.code())
                + rulePart
                + "\n文档片段（证据只能摘录自以下原文）：\n<<<\n"
                + (segment == null ? "" : segment)
                + "\n>>>\n";
    }
}
