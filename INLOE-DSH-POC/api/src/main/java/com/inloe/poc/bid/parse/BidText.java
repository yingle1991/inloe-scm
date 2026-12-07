package com.inloe.poc.bid.parse;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 原文解析的文本层工具：归一化、指纹、标题判定、目录回填与定位串。
 * 规则与 zc-mcp-gateway bid/parser.py 逐条对齐，保证两侧块序列与坐标可比对。
 */
public final class BidText {

    public static final int MAX_HEADING_LEN = 48;

    private static final Pattern WS = Pattern.compile("[\\s\\u3000\\xA0]+");
    private static final String SENT_END = "。！？；!?;";

    private static final Pattern CHAPTER =
            Pattern.compile("^第\\s*[0-9一二三四五六七八九十百零两]{1,6}\\s*[章篇部]\\s*(.{0,40})$");
    private static final Pattern ATTACHMENT =
            Pattern.compile("^附\\s*(件|表|录)\\s*[0-9一二三四五六七八九十]{0,4}[^\\n]{0,40}$");
    private static final Pattern SECTION =
            Pattern.compile("^(\\d{1,2}(?:\\.\\d{1,3}){1,3})\\s*[^\\s]{1,40}$");
    private static final Pattern ITEM_NUM = Pattern.compile("^(\\d{1,2})[、.．]\\s*[^\\s]{1,40}$");
    private static final Pattern ITEM_CN = Pattern.compile("^[一二三四五六七八九十]{1,3}[、.．]\\s*[^\\s]{1,40}$");
    private static final Pattern HEADING_STYLE =
            Pattern.compile("^(?:heading|标题)\\s*([1-5])$", Pattern.CASE_INSENSITIVE);
    private static final Pattern TOC_DIGITS = Pattern.compile("\\d+$");

    private BidText() {
    }

    public static String normalize(String text) {
        if (text == null) {
            return "";
        }
        return WS.matcher(text.replace('\u3000', ' ')).replaceAll(" ").trim();
    }

    /** 文本指纹：抹掉所有空白后取 sha256，用于补遗比对与跨文件同段落识别。 */
    public static String fingerprint(String text) {
        String compact = WS.matcher(text == null ? "" : text).replaceAll("");
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(compact.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                hex.append(Character.forDigit((b >> 4) & 0x0f, 16)).append(Character.forDigit(b & 0x0f, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static boolean isTocStyle(String style) {
        String s = style == null ? "" : style.trim().toLowerCase(Locale.ROOT);
        return s.startsWith("toc") || s.matches("目录( [1-9])?");
    }

    /** 目录行「第一章 招标公告 7」→ 标题与印刷页码；末尾超过 3 位数字不认作页码。 */
    public static TocEntry tocEntry(String text) {
        String t = text == null ? "" : text.trim();
        Matcher m = TOC_DIGITS.matcher(t);
        if (!m.find() || m.group().length() > 3) {
            return new TocEntry(t, null);
        }
        String title = t.substring(0, m.start()).replaceAll("[ \\t\\u3000.·…]+$", "");
        return new TocEntry(title, Integer.parseInt(m.group()));
    }

    /** Word 自动编号吃掉章号时，用目录条目补回「第四章」这类完整标题。 */
    public static TocEntry matchToc(List<TocEntry> toc, String title) {
        String key = WS.matcher(title == null ? "" : title).replaceAll("");
        if (key.isEmpty()) {
            return null;
        }
        TocEntry best = null;
        for (TocEntry entry : toc) {
            if (entry.key().equals(key)) {
                return entry;
            }
            if (entry.key().endsWith(key) && entry.key().length() > key.length()
                    && (best == null || entry.key().length() < best.key().length())) {
                best = entry;
            }
        }
        return best;
    }

    /** 返回 level(0=正文) 与标题；样式优先，再用「章/附件、x.y、条目号」正则与长度/标点兜底。 */
    public static Heading headingLevel(String text, String style) {
        String t = normalize(text);
        if (t.isEmpty() || t.codePointCount(0, t.length()) > MAX_HEADING_LEN
                || (SENT_END.indexOf(t.charAt(t.length() - 1)) >= 0)) {
            return new Heading(0, null);
        }
        Matcher sm = HEADING_STYLE.matcher(style == null ? "" : style.trim());
        if (sm.matches()) {
            return new Heading(Integer.parseInt(sm.group(1)), t);
        }
        if (CHAPTER.matcher(t).matches() || ATTACHMENT.matcher(t).matches()) {
            return new Heading(1, t);
        }
        Matcher num = SECTION.matcher(t);
        if (num.matches()) {
            // 章→「1．总则」→「1.4 投标人资格要求」→「1.4.2 …」，须先于条目号判定
            int dots = (int) num.group(1).chars().filter(c -> c == '.').count();
            return new Heading(Math.min(5, 2 + dots), t);
        }
        if (ITEM_NUM.matcher(t).matches() || ITEM_CN.matcher(t).matches()) {
            return new Heading(2, t);
        }
        return new Heading(0, null);
    }

    /** 人可读定位串：文件 § 章 / 节 · 表T3行7 · 块#123（+ 第N页，仅 pdf）。 */
    public static String buildLocator(String docName, String chapter, String section, int seq,
            Integer page, Integer table, Integer row) {
        List<String> parts = new ArrayList<>();
        parts.add(docName);
        if (chapter != null && !chapter.isEmpty()) {
            parts.add(chapter);
        }
        if (section != null && !section.isEmpty() && !section.equals(chapter)) {
            parts.add(section);
        }
        List<String> tail = new ArrayList<>();
        if (table != null) {
            tail.add("表T" + table + "行" + (row == null ? 0 : row));
        }
        tail.add("块#" + seq);
        StringBuilder loc = new StringBuilder(String.join(" § ", parts)).append(" · ").append(String.join(" · ", tail));
        if (page != null) {
            loc.append(" · 第").append(page).append("页");
        }
        return loc.toString();
    }

    /** 沿文档流维护「章 / 节 / 条目」上下文。 */
    public static final class Tracker {
        private String chapter;
        private String section;
        private String sub;
        private final List<Map<String, Object>> tree = new ArrayList<>();

        public void feed(int level, String title) {
            if (level == 1) {
                chapter = title;
                section = null;
                sub = null;
                add(1, title);
            } else if (level == 2) {
                section = title;
                sub = null;
                add(2, title);
            } else if (level == 3) {
                sub = title;
                add(3, title);
            }
        }

        private void add(int level, String title) {
            Map<String, Object> node = new LinkedHashMap<>();
            node.put("level", level);
            node.put("title", title);
            tree.add(node);
        }

        public String chapter() {
            return chapter;
        }

        public String section() {
            return sub != null ? sub : section;
        }

        public List<Map<String, Object>> tree() {
            return tree;
        }
    }

    public record Heading(int level, String title) {
    }

    public record TocEntry(String title, Integer page) {
        public String key() {
            return WS.matcher(title == null ? "" : title).replaceAll("");
        }
    }
}
