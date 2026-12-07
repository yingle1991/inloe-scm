package com.inloe.poc.bid.clause;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 内容主题索引（R03 双维的第二维），逐条对齐 zc-mcp-gateway bid/theme.py。
 * 类别回答「哪种审查」，主题回答「要备哪份材料」；一条同时像两个主题时（如项目经理+证书），
 * 取命中锚点最多者，其余命中写进 theme_rule 供复核。并列按声明序取前者，保证重跑结果稳定。
 * 项目概况里的「人力资源」不是拟派人员，判定前先遮蔽。
 */
public final class BidThemeIndexer {

    public static final List<String> THEMES = List.of(
            "bond", "personnel", "performance", "license", "finance", "credit",
            "price", "delivery", "format_sign", "evaluation", "tech_param", "tech_solution", "ip_other");

    public static final Map<String, String> THEME_LABELS = labels();

    public static final String UNCLASSIFIED = "unclassified";

    public static final Map<String, List<String>> ANCHORS = anchors();

    private static final Map<String, List<String>> WEAK = Map.of(
            "evaluation", List.of("说明"),
            "tech_solution", List.of("实现", "设计", "系统", "响应"));

    private static final Pattern RE_FALSE_PERSON = Pattern.compile("人力资源");

    private static final int MAX_TEXT = 1200;

    private BidThemeIndexer() {
    }

    public static Assignment assign(String title, String body, String section, String chapter) {
        Detail detail = detail(title, body, section, chapter);
        return new Assignment(detail.theme(), rule(detail.hits()));
    }

    public static Assignment assign(String text) {
        Detail detail = detailOf(text);
        return new Assignment(detail.theme(), rule(detail.hits()));
    }

    /** 评判引擎取锚点用：主题 + 全部命中词（含交叉主题），与 index 时同一入口。 */
    public static Detail detail(String title, String body, String section, String chapter) {
        StringBuilder text = new StringBuilder();
        for (String part : new String[] {title, body, section}) {
            if (part != null && !part.isBlank()) {
                if (!text.isEmpty()) {
                    text.append(' ');
                }
                text.append(part);
            }
        }
        if (text.isEmpty()) {
            text.append(chapter == null ? "" : chapter);
        }
        String source = text.toString();
        if (source.codePointCount(0, source.length()) > MAX_TEXT) {
            source = source.substring(0, source.offsetByCodePoints(0, MAX_TEXT));
        }
        return detailOf(source);
    }

    static Detail detailOf(String text) {
        if (text == null || text.isEmpty()) {
            return new Detail(UNCLASSIFIED, Map.of());
        }
        String masked = RE_FALSE_PERSON.matcher(text).replaceAll("人力■■");
        Map<String, List<String>> strong = new LinkedHashMap<>();
        Map<String, List<String>> weak = new LinkedHashMap<>();
        for (String theme : THEMES) {
            Hit hit = hits(masked, theme);
            if (!hit.strong().isEmpty()) {
                strong.put(theme, hit.strong());
            }
            if (!hit.weak().isEmpty()) {
                weak.put(theme, hit.weak());
            }
        }
        if (!strong.isEmpty()) {
            String best = best(strong);
            Map<String, List<String>> detail = new LinkedHashMap<>(strong);
            for (Map.Entry<String, List<String>> entry : weak.entrySet()) {
                List<String> merged = new ArrayList<>(detail.getOrDefault(entry.getKey(), List.of()));
                for (String word : entry.getValue()) {
                    if (!merged.contains(word)) {
                        merged.add(word);
                    }
                }
                detail.put(entry.getKey(), merged);
            }
            return new Detail(best, detail);
        }
        if (!weak.isEmpty()) {
            String best = best(weak);
            return new Detail(best, Map.of(best, weak.get(best)));
        }
        return new Detail(UNCLASSIFIED, Map.of());
    }

    private static String best(Map<String, List<String>> scored) {
        String winner = null;
        int bestScore = -1;
        for (String theme : THEMES) {
            List<String> found = scored.get(theme);
            if (found != null && found.size() > bestScore) {
                bestScore = found.size();
                winner = theme;
            }
        }
        return winner;
    }

    private static Hit hits(String text, String theme) {
        List<String> strong = new ArrayList<>();
        List<String> weak = new ArrayList<>();
        List<String> weakWords = WEAK.getOrDefault(theme, List.of());
        for (String word : ANCHORS.getOrDefault(theme, List.of())) {
            if (!text.contains(word)) {
                continue;
            }
            if (weakWords.contains(word)) {
                weak.add(word);
            } else {
                strong.add(word);
            }
        }
        return new Hit(strong, weak);
    }

    private static String rule(Map<String, List<String>> detail) {
        List<String> parts = new ArrayList<>();
        for (Map.Entry<String, List<String>> entry : detail.entrySet()) {
            if (parts.size() >= 4) {
                break;
            }
            parts.add(entry.getKey() + ":" + String.join("/", entry.getValue()));
        }
        return String.join(",", parts);
    }

    private static Map<String, String> labels() {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("bond", "保证金/保函");
        map.put("personnel", "人员与团队");
        map.put("performance", "业绩与案例");
        map.put("license", "资质与证照");
        map.put("finance", "财务与纳税");
        map.put("credit", "信誉与合规");
        map.put("price", "报价与价格");
        map.put("delivery", "交付与售后");
        map.put("format_sign", "签署与格式");
        map.put("evaluation", "评审与否决");
        map.put("tech_param", "技术参数与验收");
        map.put("tech_solution", "技术方案与功能");
        map.put("ip_other", "知产与其他");
        map.put(UNCLASSIFIED, "未归类");
        return map;
    }

    private static Map<String, List<String>> anchors() {
        Map<String, List<String>> map = new LinkedHashMap<>();
        map.put("bond", List.of("投标保证金", "保证金", "保函", "履约保证金", "抵押"));
        map.put("personnel", List.of("项目经理", "项目负责人", "技术负责人", "研发团队", "服务团队", "人员", "团队",
                "工程师", "拟派", "上岗", "执业资格", "PMP", "社保证明", "社保缴纳", "劳动关系"));
        map.put("performance", List.of("类似项目", "类似业绩", "业绩", "成功案例", "案例", "合同金额", "项目经验",
                "近三年", "中标通知书", "合同复印件"));
        map.put("license", List.of("营业执照", "资质证书", "资质等级", "许可证", "登记证书", "法人证书", "开户许可",
                "授权书", "授权委托", "资格证明", "证书"));
        map.put("finance", List.of("财务状况", "审计报告", "纳税", "税收", "营业收入", "资产", "负债", "现金流",
                "财务报表", "财报"));
        map.put("credit", List.of("失信", "诉讼", "仲裁", "行政处罚", "处罚", "黑名单", "信用记录", "信誉", "行贿",
                "重大违法", "经营异常", "信用中国", "天眼查", "企查查"));
        map.put("price", List.of("投标报价", "投标价", "报价", "价格", "金额", "含税", "不含税", "最高限价", "控制价",
                "结算", "付款", "价款", "费率"));
        map.put("delivery", List.of("工期", "交付", "进度", "实施计划", "质保", "保修", "运维", "售后服务", "响应时间",
                "培训", "上线", "验收"));
        map.put("format_sign", List.of("签字", "盖章", "签章", "骑缝", "密封", "装订", "胶装", "正本", "副本", "份数",
                "编排", "字体", "页码", "封面", "格式", "有效期", "暗标"));
        map.put("evaluation", List.of("否决", "废标", "评标", "评审", "评分", "分值", "得分", "计分", "澄清", "说明",
                "偏离", "实质性", "负偏离", "废标条款", "量化"));
        map.put("tech_param", List.of("技术参数", "性能指标", "指标", "规格", "接口", "兼容", "国产化", "适配", "等保",
                "安全要求", "性能", "容量", "并发", "部署要求"));
        map.put("tech_solution", List.of("技术方案", "功能", "模块", "架构", "平台", "系统", "算法", "模型", "设计",
                "响应", "实现"));
        map.put("ip_other", List.of("知识产权", "源代码", "专利", "著作权", "保密", "分包", "转包", "联合体", "代理"));
        return map;
    }

    public record Assignment(String theme, String themeRule) {
        public String themeLabel() {
            return THEME_LABELS.getOrDefault(theme, theme);
        }
    }

    public record Detail(String theme, Map<String, List<String>> hits) {
    }

    private record Hit(List<String> strong, List<String> weak) {
    }
}
