package com.inloe.poc.bid.response;

import com.inloe.poc.bid.BidConstants;
import com.inloe.poc.bid.clause.BidClauseClassifier;
import com.inloe.poc.bid.clause.BidThemeIndexer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 投标文件对照评判引擎（R04 五档可信结论），逐条对齐 zc-mcp-gateway bid/response.py。
 * 纯文本锚点引擎：判「满足」必须有原文证据，判「不满足」必须有同单位可比门槛，
 * 查不到一律落 insufficient——「没查到」不能写成「已满足」或「已否决」。
 */
public final class BidResponseJudge {

    public static final String METHOD = "招标条款锚点 × 投标文件成套文本块比对（纯文本层，不含 OCR 与外部数据核验）";

    private static final int MAX_EVIDENCE = 1600;
    private static final int TOP_BLOCKS = 12;

    private static final Pattern ANSWER_MARK = Pattern.compile(
            "我方|本公司|我公司|投标人承诺|承诺|已提供|提供如下|详见附件|附件见|详见第|响应如下|"
                    + "完全响应|无偏离|正偏离|已具备|已持有|拟派|配备");

    private static final Pattern RE_QUANT = Pattern.compile(
            "(\\d+(?:[.,]\\d+)?)\\s*(亿元|万元|万元整|元|人民币元|年|个月|月|日历天|自然日|日|天|小时|分钟|秒|"
                    + "人|次|份|套|台|个|项|条|类|页|分|%)");

    private static final Pattern RE_MIN = Pattern.compile("不少于|不低于|不小于|至少|以上|及以上|≥|满(?!足)");
    private static final Pattern RE_MAX = Pattern.compile("不超过|不高于|不大于|至多|以内|以下|及以下|≤");

    private static final Set<String> STOP_TERMS = Set.of(
            "要求", "提供", "投标人", "招标人", "本项目", "按照", "根据", "相关", "有关", "其他");

    private static final Map<String, Unit> UNITS = units();

    private static final Map<String, List<String>> UNITS_BY_FAMILY = unitsByFamily();

    private BidResponseJudge() {
    }

    public record Quant(String family, double value, String unit, String shown, String direction) {
    }

    public record ClauseAnchors(List<String> terms, List<Quant> quants, String theme, String category) {
    }

    public record Evidence(int score, BidEvidenceBlock block, List<String> hits) {
    }

    private record Unit(String family, double factor) {
    }

    private static Map<String, Unit> units() {
        Map<String, Unit> m = new LinkedHashMap<>();
        m.put("亿元", new Unit("money", 100_000_000d));
        m.put("万元", new Unit("money", 10_000d));
        m.put("万元整", new Unit("money", 10_000d));
        m.put("元", new Unit("money", 1d));
        m.put("人民币元", new Unit("money", 1d));
        m.put("年", new Unit("year", 1d));
        m.put("个月", new Unit("month", 1d));
        m.put("月", new Unit("month", 1d));
        m.put("日历天", new Unit("day", 1d));
        m.put("自然日", new Unit("day", 1d));
        m.put("日", new Unit("day", 1d));
        m.put("天", new Unit("day", 1d));
        m.put("小时", new Unit("hour", 1d));
        m.put("分钟", new Unit("minute", 1d));
        m.put("秒", new Unit("second", 1d));
        m.put("人", new Unit("count", 1d));
        m.put("次", new Unit("times", 1d));
        m.put("份", new Unit("count", 1d));
        m.put("套", new Unit("count", 1d));
        m.put("台", new Unit("count", 1d));
        m.put("个", new Unit("count", 1d));
        m.put("项", new Unit("count", 1d));
        m.put("条", new Unit("count", 1d));
        m.put("类", new Unit("count", 1d));
        m.put("页", new Unit("page", 1d));
        m.put("分", new Unit("score", 1d));
        m.put("%", new Unit("ratio", 1d));
        return Map.copyOf(m);
    }

    private static Map<String, List<String>> unitsByFamily() {
        Map<String, List<String>> m = new LinkedHashMap<>();
        for (Map.Entry<String, Unit> e : UNITS.entrySet()) {
            m.computeIfAbsent(e.getValue().family(), k -> new ArrayList<>()).add(e.getKey());
        }
        return m;
    }

    /** 门槛方向只看数值前后 12 字：整句同时出现「不少于」「不超过」时不猜。 */
    private static String direction(String clauseText, int pos) {
        String near = clauseText.substring(Math.max(0, pos - 12), Math.min(clauseText.length(), pos + 14));
        boolean lo = RE_MIN.matcher(near).find();
        boolean hi = RE_MAX.matcher(near).find();
        if (lo && !hi) {
            return "min";
        }
        if (hi && !lo) {
            return "max";
        }
        return null;
    }

    public static ClauseAnchors clauseAnchors(Map<String, Object> clause) {
        String category = str(clause.get("category"));
        String title = str(clause.get("title")).strip();
        String bodyText = str(clause.get("body"));
        String section = str(clause.get("section"));
        String chapter = str(clause.get("chapter"));
        String text = themeText(title, bodyText, section, chapter);
        BidThemeIndexer.Detail detail = BidThemeIndexer.detail(title, bodyText, section, chapter);

        Set<String> terms = new LinkedHashSet<>();
        for (List<String> words : detail.hits().values()) {
            terms.addAll(words);
        }
        for (String word : BidClauseClassifier.ANCHORS.getOrDefault(category, List.of())) {
            if (text.contains(word)) {
                terms.add(word);
            }
        }
        if (codePointLength(title) >= 2 && codePointLength(title) <= 8) {
            terms.add(title);
        }
        List<String> cleaned = new ArrayList<>();
        for (String t : terms) {
            if (!STOP_TERMS.contains(t) && codePointLength(t) >= 2) {
                cleaned.add(t);
            }
        }
        cleaned.sort(Comparator.naturalOrder());

        String joined = joinNonEmpty(title, bodyText);
        List<Quant> quants = new ArrayList<>();
        Matcher m = RE_QUANT.matcher(joined);
        while (m.find()) {
            Unit unit = UNITS.get(m.group(2));
            if (unit == null) {
                continue;
            }
            String dir = direction(joined, m.start());
            if (dir == null) {
                continue;
            }
            double plain = Double.parseDouble(m.group(1).replace(",", ""));
            quants.add(new Quant(unit.family(), plain * unit.factor(), m.group(2),
                    trimNumber(plain) + m.group(2), dir));
        }
        return new ClauseAnchors(cleaned, quants, detail.theme(), category);
    }

    /** 必须命中至少一个锚点词才算证据；量化条款还要求证据里出现同量纲写法。 */
    public static List<Evidence> collectEvidence(ClauseAnchors anchors, List<BidEvidenceBlock> blocks) {
        List<Evidence> scored = new ArrayList<>();
        for (BidEvidenceBlock b : blocks) {
            String text = text(b);
            if (text.isEmpty()) {
                continue;
            }
            List<String> hits = new ArrayList<>();
            for (String t : anchors.terms()) {
                if (text.contains(t)) {
                    hits.add(t);
                }
            }
            if (hits.isEmpty()) {
                continue;
            }
            boolean quantHit = false;
            for (Quant q : anchors.quants()) {
                for (String u : UNITS_BY_FAMILY.getOrDefault(q.family(), List.of())) {
                    if (text.contains(u)) {
                        quantHit = true;
                        break;
                    }
                }
                if (quantHit) {
                    break;
                }
            }
            scored.add(new Evidence(hits.size() + (quantHit ? 1 : 0), b, hits));
        }
        scored.sort(Comparator.comparingInt(Evidence::score).reversed()
                .thenComparing(e -> nz(e.block().documentId()))
                .thenComparingInt(e -> e.block().seq()));
        return scored.size() > TOP_BLOCKS ? new ArrayList<>(scored.subList(0, TOP_BLOCKS)) : scored;
    }

    /** 证据块里同量纲的数值：{归一值: [(原文写法, 出处)]}，用于不一致比对与门槛判定。 */
    static Map<Double, List<String[]>> bidValues(List<Evidence> blocks, String family, List<String> terms) {
        Map<Double, List<String[]>> got = new LinkedHashMap<>();
        for (Evidence e : blocks) {
            String text = text(e.block());
            Matcher m = RE_QUANT.matcher(text);
            while (m.find()) {
                Unit unit = UNITS.get(m.group(2));
                if (unit == null || !unit.family().equals(family)) {
                    continue;
                }
                String near = text.substring(Math.max(0, m.start() - 16), Math.min(text.length(), m.end() + 16));
                boolean nearTerm = terms.isEmpty();
                for (String t : terms) {
                    if (near.contains(t)) {
                        nearTerm = true;
                        break;
                    }
                }
                if (!nearTerm) {
                    continue;
                }
                double plain = Double.parseDouble(m.group(1).replace(",", ""));
                got.computeIfAbsent(plain * unit.factor(), k -> new ArrayList<>())
                        .add(new String[] {trimNumber(plain) + m.group(2), nz(e.block().locator())});
            }
        }
        return got;
    }

    public static Map<String, Object> judge(Map<String, Object> clause, ClauseAnchors anchors,
            List<Evidence> blocks, Map<String, String> docNames, String subject) {
        Map<String, Object> base = new LinkedHashMap<>();
        base.put("clauseId", clause.get("clauseId"));
        base.put("subject", subject);
        base.put("checkCode", "A05");
        base.put("method", METHOD);
        base.put("status", "open");

        String cat = str(clause.get("category"));
        String themeLabel = BidThemeIndexer.THEME_LABELS.getOrDefault(anchors.theme(), anchors.theme());
        String ruleRef = "R01 归口「" + BidConstants.CATEGORY_LABELS.getOrDefault(cat, cat.isEmpty() ? "未归口" : cat)
                + "」· R03 主题「" + themeLabel + "」· 锚点 "
                + (anchors.terms().isEmpty() ? "无"
                        : String.join("/", anchors.terms().subList(0, Math.min(6, anchors.terms().size()))));

        if (!enabled(clause) || "excluded".equals(cat)) {
            return verdict(base, "not_applicable", 0.9,
                    "该条已停用或列入排除审查，本轮不评判。", ruleRef,
                    "停用口径由人工在归口清单上确认，恢复启用后需重跑评判。");
        }
        if ("other".equals(cat)) {
            return verdict(base, "not_applicable", 0.6,
                    "招标背景／兜底条目，不构成对投标人的要求。", ruleRef,
                    "如人工认定其构成要求，改判类别后重跑。");
        }
        if (blocks.isEmpty()) {
            String label = anchors.terms().isEmpty() ? "该要求"
                    : String.join("/", anchors.terms().subList(0, Math.min(4, anchors.terms().size())));
            return verdict(base, "insufficient", 0.2,
                    "投标文件成套文本层未检出与「" + label + "」相关的内容。", ruleRef,
                    "未检出≠未提供：内容可能在扫描件、图片、独立证明附件或另册装订的附件里，需人工按目录核对。");
        }

        BidEvidenceBlock first = blocks.get(0).block();
        String src = first.sourceHash();
        String documentId = first.documentId();
        List<String> whereLines = new ArrayList<>();
        for (Evidence e : blocks.subList(0, Math.min(3, blocks.size()))) {
            whereLines.add(locatorLine(e.block(), docNames));
        }
        String where = String.join("；", whereLines);
        boolean answered = false;
        for (Evidence e : blocks) {
            if (ANSWER_MARK.matcher(text(e.block())).find()) {
                answered = true;
                break;
            }
        }

        for (Quant q : anchors.quants()) {
            Map<Double, List<String[]>> values = bidValues(blocks, q.family(), anchors.terms());
            String threshold = ("min".equals(q.direction()) ? "不少于" : "不超过") + q.shown();
            if (values.isEmpty()) {
                Map<String, Object> row = verdict(base, "insufficient", 0.25,
                        "检出相关内容（" + where + "）但未见同单位（" + q.unit() + "）数值，无法比对门槛 " + threshold + "。",
                        ruleRef, "金额／期限可能写在表格合计、报价明细或证照上；跨单位（年↔月）不做换算猜测。");
                return row;
            }
            if (values.size() > 1) {
                List<String> details = new ArrayList<>();
                int n = 0;
                for (List<String[]> locs : values.values()) {
                    if (n++ >= 4) {
                        break;
                    }
                    String loc = locs.get(0)[1];
                    details.add(locs.get(0)[0] + "（" + (loc.isEmpty() ? "位置未记录" : loc) + "）");
                }
                Map<String, Object> row = verdict(base, "suspect", 0.45,
                        "同一指标在成套文件里出现不一致数值：" + String.join("、", details) + "；招标要求 " + threshold + "。",
                        ruleRef, "需人工确认以哪份文件为准（正本优先／补遗优先），本引擎不代为取舍。");
                row.put("sourceHash", src);
                row.put("documentId", documentId);
                return row;
            }
            Map.Entry<Double, List<String[]>> only = values.entrySet().iterator().next();
            double value = only.getKey();
            String shown = only.getValue().get(0)[0];
            boolean ok = "min".equals(q.direction()) ? value >= q.value() : value <= q.value();
            Map<String, Object> row = verdict(base, ok ? "supported" : "violated", 0.8,
                    "招标要求：" + threshold + "；投标文件：" + shown + "（" + where + "）", ruleRef,
                    "数值比对基于文本层，单位与口径以招标文件正文为准；"
                            + "证书原件、审计报告等法定证据仍需有权主体核验。");
            row.put("sourceHash", src);
            row.put("documentId", documentId);
            return row;
        }

        if (answered) {
            Map<String, Object> row = verdict(base, "supported", 0.55,
                    "检出响应表述（" + where + "）：" + excerpt(text(first), 400), ruleRef,
                    "文本层见承诺／索引，未核验所引附件是否齐备、是否在有效期内。");
            row.put("sourceHash", src);
            row.put("documentId", documentId);
            return row;
        }
        Map<String, Object> row = verdict(base, "insufficient", 0.3,
                "检出相关表述但未见投标响应（" + where + "）：" + excerpt(text(first), 400), ruleRef,
                "该处更像招标要求的复述；需人工确认是漏答还是写在别章节／另册附件。");
        row.put("sourceHash", src);
        row.put("documentId", documentId);
        return row;
    }

    /** 纯函数：招标条款 + 该投标人成套块 → finding 行（可直接喂 store）。 */
    public static List<Map<String, Object>> checkBidder(List<Map<String, Object>> clauses,
            List<BidEvidenceBlock> blocks, Map<String, String> docNames, String subject) {
        List<Map<String, Object>> out = new ArrayList<>();
        Map<String, String> names = docNames == null ? Map.of() : docNames;
        for (Map<String, Object> clause : clauses) {
            ClauseAnchors anchors = clauseAnchors(clause);
            out.add(judge(clause, anchors, collectEvidence(anchors, blocks), names, subject));
        }
        return out;
    }

    private static Map<String, Object> verdict(Map<String, Object> base, String verdict, double confidence,
            String evidence, String ruleRef, String limitation) {
        Map<String, Object> row = new LinkedHashMap<>(base);
        row.put("verdict", verdict);
        row.put("confidence", confidence);
        row.put("evidence", evidence);
        row.put("ruleRef", ruleRef);
        row.put("limitation", limitation);
        return row;
    }

    private static String themeText(String title, String body, String section, String chapter) {
        List<String> parts = new ArrayList<>();
        for (String part : new String[] {title, body, section}) {
            if (part != null && !part.isBlank()) {
                parts.add(part);
            }
        }
        return parts.isEmpty() ? (chapter == null ? "" : chapter) : String.join(" ", parts);
    }

    private static String joinNonEmpty(String title, String body) {
        List<String> parts = new ArrayList<>();
        if (title != null && !title.isEmpty()) {
            parts.add(title);
        }
        if (body != null && !body.isEmpty()) {
            parts.add(body);
        }
        return String.join(" ", parts);
    }

    private static String locatorLine(BidEvidenceBlock block, Map<String, String> docNames) {
        String did = nz(block.documentId());
        String name = docNames.getOrDefault(did, did.length() > 8 ? did.substring(0, 8) : did);
        String loc = nz(block.locator());
        return name + "｜" + (loc.isEmpty() ? "位置未记录" : loc);
    }

    private static boolean enabled(Map<String, Object> clause) {
        Object value = clause.get("enabled");
        if (value == null) {
            return true;
        }
        if (value instanceof Boolean b) {
            return b;
        }
        if (value instanceof Number n) {
            return n.intValue() == 1;
        }
        return true;
    }

    private static String text(BidEvidenceBlock block) {
        return block.text() == null ? "" : block.text();
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static String nz(String value) {
        return value == null ? "" : value;
    }

    private static String excerpt(String text, int limit) {
        String t = text == null ? "" : text.strip();
        if (codePointLength(t) <= limit) {
            return t;
        }
        return t.substring(0, t.offsetByCodePoints(0, limit));
    }

    private static int codePointLength(String text) {
        return text.codePointCount(0, text.length());
    }

    /** Python %g 的常见形态：整数值去掉 .0，避免「10.0万元」这种不像原文的写法。 */
    static String trimNumber(double value) {
        if (value == Math.rint(value) && Math.abs(value) < 1e15) {
            return String.valueOf((long) value);
        }
        String s = String.valueOf(value);
        return s.contains(".") ? s.replaceAll("0+$", "").replaceAll("\\.$", "") : s;
    }
}
