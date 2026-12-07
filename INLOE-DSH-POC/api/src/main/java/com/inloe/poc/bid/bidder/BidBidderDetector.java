package com.inloe.poc.bid.bidder;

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
 * 投标人自动识别：从封面/落款/资格声明与文件名推出投标人全称，逐条对齐 zc bid/bidder.py。
 * 只做建议不做代填：误标会让整套证据池归错家，比漏标更难发现；
 * 招标文件里出现过的机构名多半是招标人/代理机构，反向扣分；无文本层一律 low。
 */
public final class BidBidderDetector {

    private static final String ORG_SUFFIX =
            "股份有限公司|有限责任公司|有限公司|集团有限公司|集团公司|公司|集团|"
                    + "研究院|设计院|研究所|研发中心|工程局|事务所|服务中心|检测中心|中心|厂";

    private static final Pattern RE_ORG = Pattern.compile(
            "[\\u4e00-\\u9fa5][^\\s，,、;；。:：！!？?（）()【】\\[\\]{}\"'“”‘’|/\\\\《》]{1,36}?(?:" + ORG_SUFFIX + ")");

    private static final Pattern RE_LABEL = Pattern.compile(
            "(?:投标人名称|投标单位(?:全称)?|投标供应商|供应商名称|响应人名称|竞标人|投标方|单位名称|公司名称|投标人)"
                    + "\\s*[（(]?\\s*(?:全称|名称)?\\s*[）)]?\\s*[:：]\\s*"
                    + "[^\\s，,、;；。:：！!？?]{4,32}?(?:" + ORG_SUFFIX + ")");

    private static final Pattern RE_BIDDER_ANCHOR = Pattern.compile(
            "投标人|投标单位|投标方|响应人|竞标人|供应商|营业执照|统一社会信用代码|"
                    + "法定代表人|资格证明文件|投标保证金");

    private static final Pattern RE_SEAL = Pattern.compile("[（(]?(?:盖章|公章|签字|手签)[）)]?");

    private static final Pattern RE_JUNK_CUT = Pattern.compile("[了与由为在请该这我你他须需将至据按应各]");

    private static final Pattern RE_NOT_BIDDER =
            Pattern.compile("招标代理|采购代理|交易（中心）|公共资源交易中心|财政局|审计局|纪委");

    private static final Pattern RE_FRAGMENT =
            Pattern.compile("^(?:股份|有限责任|有限|集团|公司|中心|厂|研究院|设计院|研究所|事务所)");

    private static final Pattern RE_FILE_NOISE = Pattern.compile(
            "（.*?）|\\(.*?\\)|投标文件|投标书|技术标|商务标|资信标|资格(?:文件)?|报价|清单|正本|副本|扫描件"
                    + "|电子(?:版|文件)?|第[一二三四五六七八九十]+册|\\d{4,}|V\\d+(?:\\.\\d+)*|[_.\\s]+$");

    private BidBidderDetector() {
    }

    public record Block(int seq, String kind, String text, String chapter, Integer page, String locator) {
    }

    public record Document(String id, String name, String kind, String subject) {
    }

    /** 原文机构名候选：修剪前文噪声、长度与黑名单过滤；修剪后太短就不修，避免把真名拆成残名。 */
    public static List<String> orgNames(String text) {
        List<String> out = new ArrayList<>();
        Matcher m = RE_ORG.matcher(text == null ? "" : text);
        while (m.find()) {
            String name = m.group();
            String head = codePointLength(name) > 4 ? name.substring(0, name.length() - 3) : name;
            Matcher cut = RE_JUNK_CUT.matcher(head);
            if (cut.find()) {
                int after = codePointLength(name) - codePointLength(name.substring(0, cut.end()));
                if (after >= 5) {
                    name = name.substring(cut.end());
                }
            }
            int len = codePointLength(name);
            if (len < 5 || len > 32 || RE_NOT_BIDDER.matcher(name).find()
                    || RE_FRAGMENT.matcher(name).find()) {
                continue;
            }
            out.add(name);
        }
        return out;
    }

    /** 标签式声明的公司名（最高精度）：只取「投标人名称：」后面那段。 */
    public static List<String> labelNames(String text) {
        List<String> out = new ArrayList<>();
        Matcher m = RE_LABEL.matcher(text == null ? "" : text);
        while (m.find()) {
            String[] parts = m.group().split("：");
            String tail = parts[parts.length - 1];
            String[] colons = tail.split(":");
            out.add(colons[colons.length - 1]);
        }
        return out;
    }

    public static String fromFilename(String name) {
        String base = basenameNoExt(name);
        List<String> names = orgNames(base);
        if (!names.isEmpty()) {
            return names.stream().max(Comparator.comparingInt(BidBidderDetector::codePointLength)).orElse(null);
        }
        String head = clean(RE_FILE_NOISE.matcher(base).replaceAll(" "));
        int len = codePointLength(head);
        return len >= 5 && len <= 40 ? head : null;
    }

    /**
     * 单份投标文件 → 投标人候选与建议（不写库）。
     * tenderNames 是本项目招标文件里出现过的机构名，用来压掉招标人/代理机构。
     */
    public static Map<String, Object> detect(Document document, List<Block> blocks,
            Set<String> tenderNames, String filenameHint) {
        Map<String, Candidate> cands = new LinkedHashMap<>();
        Set<String> tender = tenderNames == null ? Set.of() : tenderNames;

        String hint = filenameHint != null ? filenameHint : fromFilename(document.name());
        if (hint != null && !hint.isEmpty()) {
            Candidate info = slot(cands, hint);
            info.score += 30;
            info.sources.add("filename");
        }

        Set<String> cover = new LinkedHashSet<>();
        Set<String> anchorHit = new LinkedHashSet<>();
        for (int idx = 0; idx < blocks.size(); idx++) {
            Block b = blocks.get(idx);
            String text = b.text() == null ? "" : b.text();
            List<String> names = orgNames(text);
            if (names.isEmpty()) {
                continue;
            }
            Integer page = b.page();
            boolean onCover = (page != null && page <= 3)
                    || ("heading".equals(b.kind()) && idx <= 60);
            Set<String> labeled = new LinkedHashSet<>(labelNames(text));
            labeled.retainAll(names);
            boolean anchored = RE_BIDDER_ANCHOR.matcher(text).find() || RE_SEAL.matcher(text).find();
            for (String name : names) {
                Candidate info = slot(cands, name);
                info.freq++;
                info.sources.add("text");
                if (labeled.contains(name)) {
                    info.score += 60;
                    info.sources.add("label");
                } else if (anchored) {
                    info.score += 25;
                    anchorHit.add(name);
                }
                if (onCover) {
                    cover.add(name);
                }
                if (info.evidence.size() < 3) {
                    Map<String, Object> ev = new LinkedHashMap<>();
                    ev.put("seq", b.seq());
                    ev.put("page", page);
                    ev.put("chapter", b.chapter());
                    ev.put("locator", b.locator());
                    ev.put("excerpt", excerpt(text));
                    if (labeled.contains(name)) {
                        info.evidence.add(0, ev);
                    } else {
                        info.evidence.add(ev);
                    }
                }
            }
        }
        for (String name : cover) {
            cands.get(name).score += 20;
        }
        for (String name : anchorHit) {
            cands.get(name).score += 10;
        }
        for (Candidate info : cands.values()) {
            info.score += Math.min(info.freq, 8) * 3;
            if (tender.contains(info.name)) {
                info.score -= 40;
                info.sources.add("also-in-tender");
            }
        }

        List<Candidate> rows = new ArrayList<>(merge(cands).values());
        rows.sort(Comparator.comparingInt(Candidate::score).reversed()
                .thenComparing(Comparator.comparingInt(Candidate::freq).reversed())
                .thenComparing(c -> c.name));
        for (int i = 0; i < rows.size(); i++) {
            Candidate r = rows.get(i);
            int margin = i + 1 < rows.size() ? r.score - rows.get(i + 1).score : 100;
            r.confidence = (r.score >= 95 && margin >= 20) ? "high" : r.score >= 60 ? "medium" : "low";
        }

        Candidate top = !rows.isEmpty() && rows.get(0).score > 0 ? rows.get(0) : null;
        boolean noText = blocks.isEmpty();
        String note;
        if (noText) {
            note = "该文档解析出 0 个文本块（多半是扫描件/图片型 PDF），只能按文件名猜测，"
                    + "请对照原文件确认后再采用";
        } else if (document.subject() != null && !document.subject().isEmpty()) {
            note = "该文档已标投标人：" + document.subject() + "，识别结果仅供参考";
        } else {
            note = "识别结果仅为建议：请核对封面/营业执照写法后再采用";
        }

        List<Map<String, Object>> candidates = new ArrayList<>();
        for (Candidate c : rows.subList(0, Math.min(5, rows.size()))) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", c.name);
            row.put("score", c.score);
            row.put("freq", c.freq);
            row.put("sources", new ArrayList<>(c.sources));
            row.put("confidence", c.confidence);
            row.put("evidence", c.evidence);
            candidates.add(row);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("documentId", document.id());
        result.put("name", document.name());
        result.put("kind", document.kind());
        result.put("subject", document.subject());
        result.put("blocks", blocks.size());
        result.put("candidates", candidates);
        result.put("suggested", top == null ? null : top.name);
        result.put("confidence", top == null || top.confidence == null ? "none" : top.confidence);
        result.put("fromFilename", hint);
        result.put("noTextLayer", noText);
        result.put("note", note);
        return result;
    }

    private static Candidate slot(Map<String, Candidate> cands, String name) {
        return cands.computeIfAbsent(name, k -> new Candidate(k));
    }

    /** 写法收敛：短写法被长写法包含时视为同一实体（分数取大，频次与依据合并）。 */
    static Map<String, Candidate> merge(Map<String, Candidate> cands) {
        List<String> names = new ArrayList<>(cands.keySet());
        names.sort(Comparator.comparingInt(BidBidderDetector::codePointLength).reversed()
                .thenComparing(Comparator.naturalOrder()));
        Map<String, Candidate> merged = new LinkedHashMap<>();
        for (String name : names) {
            Candidate info = cands.get(name);
            String host = null;
            for (String k : merged.keySet()) {
                if (k.contains(name)) {
                    host = k;
                    break;
                }
            }
            if (host != null) {
                Candidate h = merged.get(host);
                h.score = Math.max(h.score, info.score);
                h.freq += info.freq;
                h.sources.addAll(info.sources);
                for (Map<String, Object> ev : info.evidence) {
                    if (h.evidence.size() < 3) {
                        h.evidence.add(ev);
                    }
                }
            } else {
                merged.put(name, info.copy());
            }
        }
        return merged;
    }

    private static String basenameNoExt(String name) {
        String base = name == null ? "" : name;
        int slash = Math.max(base.lastIndexOf('/'), base.lastIndexOf('\\'));
        if (slash >= 0) {
            base = base.substring(slash + 1);
        }
        int dot = base.lastIndexOf('.');
        return dot > 0 ? base.substring(0, dot) : base;
    }

    private static String clean(String s) {
        String t = s == null ? "" : s.replaceAll("\\s+", " ").strip();
        return t.replaceAll("^[\\s\\-_·—]+|[\\s\\-_·—]+$", "");
    }

    private static String excerpt(String text) {
        String t = clean(text);
        return codePointLength(t) > 120 ? t.substring(0, t.offsetByCodePoints(0, 120)) + "…" : t;
    }

    private static int codePointLength(String text) {
        return text == null ? 0 : text.codePointCount(0, text.length());
    }

    static final class Candidate {
        final String name;
        int score;
        int freq;
        final Set<String> sources = new LinkedHashSet<>();
        final List<Map<String, Object>> evidence = new ArrayList<>();
        String confidence;

        Candidate(String name) {
            this.name = name;
        }

        int score() {
            return score;
        }

        int freq() {
            return freq;
        }

        Candidate copy() {
            Candidate c = new Candidate(name);
            c.score = score;
            c.freq = freq;
            c.sources.addAll(sources);
            c.evidence.addAll(evidence);
            c.confidence = confidence;
            return c;
        }
    }
}
