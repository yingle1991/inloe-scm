package com.inloe.poc.bid.export;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 导出排版共用的口径映射与文本处理；与 zc-mcp-gateway bid/export.py 保持一致。 */
final class BidExportSupport {

    /** 主题 → (责任岗位, 需准备材料)，岗位口径照抄投标中心现有分工。 */
    static final Map<String, String[]> ASSIGN = assign();

    static final List<String[]> PLAN_SHEETS = List.of(
            new String[] {"disqualify", "废标红线"},
            new String[] {"qualification", "资格要求"},
            new String[] {"scoring", "评分项"},
            new String[] {"format", "格式要求"},
            new String[] {"technical", "技术要求"},
            new String[] {"manual_review", "待人工复核"});

    static final String[] COLUMNS = {"序号", "条款号", "内容主题", "招标类别", "归口方式", "要求摘要",
            "编列内容/技术规格", "责任岗位", "需准备材料", "完成情况", "核查结论", "依据定位", "原文块定位", "指纹"};

    static final int[] WIDTHS = {6, 10, 14, 12, 14, 46, 52, 12, 30, 10, 16, 30, 34, 12};

    private BidExportSupport() {
    }

    static String role(String theme) {
        return ASSIGN.getOrDefault(theme, ASSIGN.get("unclassified"))[0];
    }

    static String materials(String theme) {
        return ASSIGN.getOrDefault(theme, ASSIGN.get("unclassified"))[1];
    }

    static String methodLabel(Object method) {
        String value = str(method);
        if ("manual".equals(value)) {
            return "人工改判";
        }
        if ("llm_assist".equals(value)) {
            return "AI 归口·待复核";
        }
        return "规则";
    }

    static String locatorLine(Map<String, Object> clause) {
        StringBuilder out = new StringBuilder();
        String chapter = str(clause.get("chapter"));
        String section = str(clause.get("section"));
        Object page = clause.get("page");
        if (!chapter.isEmpty()) {
            out.append(chapter);
        }
        if (!section.isEmpty()) {
            if (!out.isEmpty()) {
                out.append(' ');
            }
            out.append("§ ").append(section);
        }
        if (page instanceof Number number && number.intValue() > 0) {
            if (!out.isEmpty()) {
                out.append(' ');
            }
            out.append('P').append(number.intValue());
        }
        return out.toString();
    }

    static String cut(String text, int max) {
        if (text == null) {
            return "";
        }
        if (text.codePointCount(0, text.length()) <= max) {
            return text;
        }
        return text.substring(0, text.offsetByCodePoints(0, max));
    }

    static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    static int intOf(Object value) {
        return value instanceof Number number ? number.intValue() : 0;
    }

    static String judge(Map<String, Map<String, Object>> findings, Object clauseId) {
        if (findings == null || clauseId == null) {
            return "";
        }
        Map<String, Object> finding = findings.get(String.valueOf(clauseId));
        if (finding == null) {
            return "";
        }
        Object verdict = finding.get("verdict");
        if (verdict == null) {
            return "";
        }
        return com.inloe.poc.bid.BidConstants.VERDICT_LABELS
                .getOrDefault(String.valueOf(verdict), String.valueOf(verdict));
    }

    private static Map<String, String[]> assign() {
        Map<String, String[]> map = new LinkedHashMap<>();
        map.put("license", new String[] {"资质管理员", "营业执照/资质证书/许可证等证照影印件"});
        map.put("credit", new String[] {"资质管理员", "信用中国截图、无失信承诺函"});
        map.put("finance", new String[] {"财务口", "审计报告、纳税与社保凭证"});
        map.put("personnel", new String[] {"人力口", "拟派人员花名册、证书、社保证明"});
        map.put("performance", new String[] {"商务经理", "类似业绩合同/中标通知书原件备查"});
        map.put("bond", new String[] {"财务口", "投标保证金转账凭证"});
        map.put("price", new String[] {"报价负责人", "分项报价表、最高限价对照"});
        map.put("delivery", new String[] {"项目经理", "实施/交付/质保/培训方案"});
        map.put("format_sign", new String[] {"标书编制组", "签署盖章页、装订密封与份数核对"});
        map.put("evaluation", new String[] {"商务经理", "评分项响应索引表"});
        map.put("tech_param", new String[] {"技术负责人", "技术参数逐条响应表"});
        map.put("tech_solution", new String[] {"技术负责人", "技术方案与功能实现说明"});
        map.put("ip_other", new String[] {"法务合规", "知识产权/保密/分包承诺"});
        map.put("unclassified", new String[] {"项目负责人", "待人工判定归属"});
        return map;
    }
}
