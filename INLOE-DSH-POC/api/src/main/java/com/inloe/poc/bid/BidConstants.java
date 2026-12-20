package com.inloe.poc.bid;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 招投标业务域共用词表。代码与 zc-mcp-gateway（bid/store.py、bid/theme.py）保持一致，
 * 保证解析、审查、导出三侧口径不漂移。
 */
public final class BidConstants {

    public static final String SCHEMA_VERSION = "bid-tools/v1";

    /** 十类要求归口，声明序即清单展示序。 */
    public static final List<String> CATEGORY_CODES = List.of(
            "qualification", "disqualify", "mandatory", "format", "scoring",
            "drafting", "technical", "other", "manual_review", "excluded");

    public static final Map<String, String> CATEGORY_LABELS = labels(
            "qualification", "资格要求",
            "disqualify", "废标红线",
            "mandatory", "硬性响应",
            "format", "格式要求",
            "scoring", "评分项",
            "drafting", "编制要求",
            "technical", "技术要求",
            "other", "其他归类",
            "manual_review", "待人工复核",
            "excluded", "排除审查");

    /** 内容主题（双维索引第二维），unclassified 为兜底。 */
    public static final List<String> THEME_CODES = List.of(
            "bond", "personnel", "performance", "license", "finance", "credit",
            "price", "delivery", "format_sign", "evaluation", "tech_param",
            "tech_solution", "ip_other", "unclassified");

    public static final Map<String, String> THEME_LABELS = labels(
            "bond", "保证金/保函",
            "personnel", "人员与团队",
            "performance", "业绩与案例",
            "license", "资质与证照",
            "finance", "财务与纳税",
            "credit", "信誉与合规",
            "price", "报价与价格",
            "delivery", "交付与售后",
            "format_sign", "签署与格式",
            "evaluation", "评审与否决",
            "tech_param", "技术参数与验收",
            "tech_solution", "技术方案与功能",
            "ip_other", "知产与其他",
            "unclassified", "未归类");

    public static final List<String> VERDICTS = List.of(
            "supported", "violated", "suspect", "insufficient", "not_applicable");

    public static final Map<String, String> VERDICT_LABELS = labels(
            "supported", "文件证据支持满足",
            "violated", "已验证不满足",
            "suspect", "疑似问题",
            "insufficient", "证据不足待确认",
            "not_applicable", "不适用");

    /** 严重度：废标阻断 / 高风险 / 一般 / 优化。 */
    public static final List<String> SEVERITIES = List.of("BLOCKER", "HIGH", "MEDIUM", "LOW");

    public static final Map<String, String> SEVERITY_LABELS = labels(
            "BLOCKER", "废标阻断",
            "HIGH", "高风险",
            "MEDIUM", "一般",
            "LOW", "优化");

    /** 围串标证据等级。 */
    public static final List<String> EVIDENCE_LEVELS = List.of(
            "Level-1", "Level-2", "Level-3", "Level-4");

    public static final List<String> DOC_KINDS = List.of(
            "tender", "addendum", "clarify", "bid", "boq", "other");

    public static final List<String> DOC_KIND_LABELS = List.of(
            "招标文件", "补遗", "澄清", "投标文件", "报价清单", "其他");

    public static final List<String> ARTIFACT_KINDS = List.of("plan", "report", "other");

    public static final List<String> FINDING_STATUS = List.of(
            "open", "confirmed", "rejected", "clarified");

    /** 项目阶段，与 zc-mcp-gateway store.PROJECT_STAGES 对齐。 */
    public static final List<String> PROJECT_STAGES = List.of(
            "tender", "evaluating", "awarded", "archived");

    public static final Map<String, String> PROJECT_STAGE_LABELS = labels(
            "tender", "发标",
            "evaluating", "评标",
            "awarded", "定标",
            "archived", "归档");

    private BidConstants() {
    }

    private static Map<String, String> labels(String... pairs) {
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put(pairs[i], pairs[i + 1]);
        }
        return Collections.unmodifiableMap(map);
    }
}
