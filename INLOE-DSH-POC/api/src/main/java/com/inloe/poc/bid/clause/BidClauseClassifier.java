package com.inloe.poc.bid.clause;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * 十类要求归口引擎（R01 规则层），逐条对齐 zc-mcp-gateway bid/categorize.py。
 * 锚点词来自真实招标样本实测：红线句式不一，所以 disqualify 认「否决」等单词；一条原文命中多类时按
 * 优先级取最高者入清单，其余命中写进 rule_ref 备查；口径保留/多套门槛/招标方留空一律待人工复核。
 * 低信号条目（模板填空、无条款号亦无义务词）不删除，置 enabled=0 留库。
 */
public final class BidClauseClassifier {

    public static final List<String> PRIORITY = List.of(
            "disqualify", "qualification", "scoring", "format", "drafting", "technical", "mandatory");

    public static final Map<String, List<String>> ANCHORS = anchors();

    private static final List<ChapterHint> CHAPTER_HINTS = List.of(
            new ChapterHint(Pattern.compile("技术标准|技术需求|招标要求"), "technical"),
            new ChapterHint(Pattern.compile("评标办法|评分"), "scoring"),
            new ChapterHint(Pattern.compile("资格要求|资格条件|投标人资格"), "qualification"),
            new ChapterHint(Pattern.compile("投标文件（格式）|格式"), "format"));

    private static final Pattern RE_EXCLUDED_CH = Pattern.compile("合同样本|合同条款|协议书|廉洁|保密");
    private static final Pattern RE_OTHER_CH = Pattern.compile("招标公告|项目概况|招标范围|项目背景");
    private static final Pattern RE_AMBIGUOUS =
            Pattern.compile("以招标人.{0,6}解释为准|以最终解释|另行通知|视情况|由招标人确定");
    private static final Pattern RE_OR =
            Pattern.compile("[；;].{0,40}或者?.{0,40}(资质|等级|业绩|证书)");
    private static final Set<String> EMPTY_BODY = Set.of("", "/", "—", "-", "无", "不适用", "/。");

    private static final Pattern RE_CLAUSE_CODE = Pattern.compile("^\\d{1,2}(?:\\.\\d{1,3}){0,4}$");
    private static final Pattern RE_ENUM_LEAD = Pattern.compile(
            "^(?:[（(]?[0-9]{1,3}[）)、.．]|\\d{1,3}\\.\\d{1,3}|[（(][一二三四五六七八九十]{1,3}[）)])");
    private static final Pattern RE_MODAL = Pattern.compile(
            "不得|必须|应当|应该|禁止|严禁|须|(?<!供)应|需|拒收|退回|不予受理|视为|一式|加盖|逾期");
    private static final Pattern RE_SCORE = Pattern.compile("\\d+\\s*分|满分|得分|扣分|评标价|基准价|权重");
    private static final Pattern RE_LABEL = Pattern.compile("[：:]\\s*$|[＿_]{2,}|_{3,}");

    /** 模型消歧只补评审口径最重的章节（Java 侧暂未接反向通道，仅用于统计候选数）。 */
    private static final Pattern RE_ASSIST_CH = Pattern.compile(
            "投标人须知|须知前附表|前附表|资格要求|资格条件|评标办法|评标基准|评审|审查|技术(要求|需求|参数)|响应");

    private static final int MAX_TITLE = 120;
    private static final int MAX_BODY = 1200;
    private static final int ASSIST_MIN_CHARS = 12;

    private BidClauseClassifier() {
    }

    public static List<BidClauseDraft> categorize(List<BidClauseBlock> blocks) {
        List<BidClauseDraft> clauses = new ArrayList<>();
        for (BidClauseBlock block : blocks) {
            String text = block.text() == null ? "" : block.text().trim();
            if (text.codePointCount(0, text.length()) < 4) {
                continue;
            }
            boolean fromHeading = "heading".equals(block.kind());
            // 标题一般只作章节上下文；但带义务/后果词的编号标题本身就是红线引子
            if (fromHeading && !(RE_MODAL.matcher(text).find() || !matched(text, "disqualify").isEmpty())) {
                continue;
            }
            Row row = splitRow(block.cells());
            String titleSrc = joinNonEmpty(block.cells());
            if (titleSrc.isEmpty()) {
                titleSrc = text;
            }
            String chapter = nz(block.chapter());
            String section = nz(block.section());
            String context = contextOf(chapter, section);
            Pick pick = pick(text, context);
            String category = pick.winner();
            Map<String, List<String>> hits = pick.hits();
            if (RE_EXCLUDED_CH.matcher(chapter).find() || RE_EXCLUDED_CH.matcher(section).find()) {
                category = "excluded";
            } else if (category == null) {
                category = RE_OTHER_CH.matcher(chapter).find() || RE_OTHER_CH.matcher(section).find()
                        ? "other" : null;
            }
            if (category == null) {
                continue;
            }
            String review = needsReview(text, row.body());
            if (review != null && !"excluded".equals(category)) {
                category = "manual_review";
            }
            boolean strong = row.code() != null
                    || RE_ENUM_LEAD.matcher(text).find()
                    || RE_MODAL.matcher(text).find()
                    || RE_SCORE.matcher(text).find();
            String lowReason = null;
            if (!strong) {
                lowReason = "低信号（无条款号/编号/义务词/分值）";
            } else if (RE_LABEL.matcher(text).find() && !RE_MODAL.matcher(text).find()) {
                lowReason = "模板填空行";
            }
            String ruleRef = ruleRef(category, context, hits, review, fromHeading, lowReason);
            String title = hasText(row.title()) ? row.title() : titleSrc;
            String body = row.body() == null ? text : row.body();
            clauses.add(new BidClauseDraft(
                    category,
                    row.code(),
                    cut(title, MAX_TITLE),
                    cut(body, MAX_BODY),
                    chapter,
                    section,
                    block.page(),
                    block.locator(),
                    block.sourceHash(),
                    keywords(hits),
                    lowReason == null,
                    clauses.size(),
                    "rule",
                    ruleRef));
        }
        return clauses;
    }

    /** 规则未命中、又落在须知/资格/评审章且具备义务词/编号/分值的块 → 模型消歧候选。 */
    public static List<BidClauseBlock> assistCandidates(List<BidClauseBlock> blocks) {
        List<BidClauseBlock> out = new ArrayList<>();
        for (BidClauseBlock block : blocks) {
            String text = block.text() == null ? "" : block.text().trim();
            if (text.codePointCount(0, text.length()) < ASSIST_MIN_CHARS || "heading".equals(block.kind())) {
                continue;
            }
            String chapter = nz(block.chapter());
            String section = nz(block.section());
            if (!(RE_ASSIST_CH.matcher(chapter).find() || RE_ASSIST_CH.matcher(section).find())) {
                continue;
            }
            if (RE_EXCLUDED_CH.matcher(chapter).find() || RE_EXCLUDED_CH.matcher(section).find()) {
                continue;
            }
            if (pick(text, contextOf(chapter, section)).winner() != null) {
                continue;
            }
            if (!(RE_MODAL.matcher(text).find() || RE_ENUM_LEAD.matcher(text).find()
                    || RE_SCORE.matcher(text).find())) {
                continue;
            }
            out.add(block);
        }
        return out;
    }

    static String contextOf(String chapter, String section) {
        for (ChapterHint hint : CHAPTER_HINTS) {
            if (hint.pattern().matcher(chapter).find() || hint.pattern().matcher(section).find()) {
                return hint.category();
            }
        }
        return null;
    }

    static Pick pick(String text, String context) {
        Map<String, List<String>> hits = new LinkedHashMap<>();
        for (String category : PRIORITY) {
            List<String> found = matched(text, category);
            if (!found.isEmpty()) {
                hits.put(category, found);
            }
        }
        if (hits.isEmpty()) {
            return new Pick(context, hits);
        }
        for (String category : PRIORITY) {
            if (hits.containsKey(category)) {
                return new Pick(category, hits);
            }
        }
        return new Pick(null, hits);
    }

    static List<String> matched(String text, String category) {
        List<String> found = new ArrayList<>();
        for (String word : ANCHORS.getOrDefault(category, List.of())) {
            if (text.contains(word)) {
                found.add(word);
            }
        }
        return found;
    }

    /** 供模型消歧合并时复用的复核判定（招标方留空/解释权保留/多套门槛）。 */
    public static String reviewReason(String text, String body) {
        return needsReview(text, body);
    }

    private static String needsReview(String text, String body) {
        if (body != null && EMPTY_BODY.contains(body.trim())) {
            return "招标方未填列";
        }
        if (RE_AMBIGUOUS.matcher(text).find()) {
            return "解释权/口径保留";
        }
        if (RE_OR.matcher(text).find()) {
            return "多套门槛并存";
        }
        return null;
    }

    /** 前附表/评分表行 → (条款号, 标题, 编列内容)；首列是「1.4.1」这类条款号才认定位成功。 */
    private static Row splitRow(List<String> cells) {
        List<String> raw = new ArrayList<>();
        if (cells != null) {
            for (String cell : cells) {
                raw.add(cell == null ? "" : cell.trim());
            }
        }
        if (raw.stream().allMatch(String::isEmpty)) {
            return new Row(null, null, null);
        }
        if (RE_CLAUSE_CODE.matcher(raw.get(0)).matches()) {
            String title = raw.size() > 1 ? raw.get(1) : "";
            String body = raw.size() > 2 ? joinNonEmpty(raw.subList(2, raw.size())) : null;
            return new Row(raw.get(0), title, body);
        }
        return new Row(null, null, joinNonEmpty(raw));
    }

    private static String ruleRef(String category, String context, Map<String, List<String>> hits,
            String review, boolean fromHeading, String lowReason) {
        List<String> parts = new ArrayList<>();
        int used = 0;
        for (Map.Entry<String, List<String>> entry : hits.entrySet()) {
            if (used++ >= 4) {
                break;
            }
            parts.add(entry.getKey() + ":" + String.join("/", entry.getValue()));
        }
        if (hits.isEmpty()) {
            parts.add("chapter:" + (context == null ? category : context));
        }
        if ("excluded".equals(category)) {
            parts.add("章节判定为中标后/非投标范围");
        }
        if (review != null) {
            parts.add(review);
        }
        if (fromHeading) {
            parts.add("编号标题带义务词，作清单引子保留");
        }
        if (lowReason != null) {
            parts.add(lowReason);
        }
        return cut(String.join(" ｜ ", parts), 400);
    }

    private static List<String> keywords(Map<String, List<String>> hits) {
        TreeSet<String> words = new TreeSet<>();
        for (List<String> found : hits.values()) {
            words.addAll(found);
        }
        return words.stream().limit(8).toList();
    }

    private static String joinNonEmpty(List<String> cells) {
        if (cells == null) {
            return "";
        }
        List<String> parts = new ArrayList<>();
        for (String cell : cells) {
            String value = cell == null ? "" : cell.trim();
            if (!value.isEmpty()) {
                parts.add(value);
            }
        }
        return String.join(" ", parts);
    }

    static String cut(String text, int max) {
        if (text == null) {
            return null;
        }
        if (text.codePointCount(0, text.length()) <= max) {
            return text;
        }
        return text.substring(0, text.offsetByCodePoints(0, max));
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static String nz(String value) {
        return value == null ? "" : value;
    }

    private static Map<String, List<String>> anchors() {
        Map<String, List<String>> map = new LinkedHashMap<>();
        map.put("disqualify", List.of("否决", "作废标处理", "按废标处理", "予以废标", "其投标作废标",
                "投标无效", "无效标", "不予受理", "拒绝其投标", "取消投标资格", "取消中标资格", "废标",
                "视为无效", "不予退还"));
        map.put("qualification", List.of("营业执照", "资质等级", "资质证书", "类似项目", "业绩",
                "财务状况", "审计报告", "纳税", "社会保险", "信用记录", "失信被执行人", "黑名单",
                "项目负责人", "项目经理", "资格要求", "资格条件", "资格审查"));
        map.put("scoring", List.of("分值", "评分", "评标基准价", "权重", "得分", "计分", "量化",
                "评审因素", "优、良、中"));
        map.put("format", List.of("密封", "装订", "份数", "正本", "副本", "签字", "盖章", "签章",
                "编排", "字体", "字号", "页码", "封面", "暗标", "电子版", "胶装", "骑缝", "格式"));
        map.put("drafting", List.of("投标文件组成", "编制要求", "编制说明", "目录", "页数", "逐项响应",
                "逐条响应", "不得增删", "按要求填写"));
        map.put("technical", List.of("技术参数", "功能模块", "性能指标", "工期", "质保", "响应时间",
                "国产化", "部署", "接口", "兼容", "等保", "安全要求", "技术标准", "规格", "验收"));
        map.put("mandatory", List.of("必须", "应当", "不得", "实质性", "负偏离", "承诺", "无条件接受",
                "严禁", "投标保证金", "履约保证金", "保函"));
        return map;
    }

    public record Pick(String winner, Map<String, List<String>> hits) {
    }

    record Row(String code, String title, String body) {
    }

    private record ChapterHint(Pattern pattern, String category) {
    }
}
