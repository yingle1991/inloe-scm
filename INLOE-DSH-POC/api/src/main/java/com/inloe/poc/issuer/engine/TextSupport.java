package com.inloe.poc.issuer.engine;

import com.inloe.poc.issuer.facts.DocumentFacts;
import com.inloe.poc.issuer.facts.FactValue;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * keyword/completeness 共用的文本处理：取文本事实、切句、章节分段、否定语境识别。
 * 章节标题约定：【章节名】行或「第X章/节/部分 …」行；无标题时全文为一段（章节未知）。
 */
final class TextSupport {

    private TextSupport() {
    }

    /** 否定/禁止设置语境：命中词出现在该语境时降 suspect，不硬判。 */
    static final List<String> NEGATION_CUES = List.of(
            "不得设置", "不得要求", "不得限定", "不得以", "不得作为", "禁止设置", "严禁设置",
            "不设置", "不要求", "未设置", "无须", "无需", "不作为资格条件", "不作为门槛");

    private static final Pattern BRACKET_HEADING = Pattern.compile("^【(.+?)】.*$");
    private static final Pattern CHAPTER_HEADING =
            Pattern.compile("^第[一二三四五六七八九十百\\d]+[章节部分]\\s*(.*)$");

    record Section(String title, String body) {
    }

    static Optional<FactValue> textFact(DocumentFacts facts, String field) {
        return facts.get(field).filter(f -> f.valueText() != null && !f.valueText().isBlank());
    }

    /** 按句切分（。；; 与换行），保留非空句。 */
    static List<String> sentences(String text) {
        List<String> out = new ArrayList<>();
        for (String s : text.split("[。；;\\n]+")) {
            String t = s.trim();
            if (!t.isEmpty()) {
                out.add(t);
            }
        }
        return out;
    }

    static boolean hasNegation(String sentence) {
        return NEGATION_CUES.stream().anyMatch(sentence::contains);
    }

    /**
     * 章节分段。返回段列表；首段 title 为空串表示标题前正文。
     * 全文无任何标题时只有一段且 title 为空串（章节位置不可判）。
     */
    static List<Section> sections(String text) {
        List<Section> out = new ArrayList<>();
        String title = "";
        StringBuilder body = new StringBuilder();
        boolean seenHeading = false;
        for (String line : text.split("\\n")) {
            String t = line.trim();
            String heading = headingOf(t);
            if (heading != null) {
                if (seenHeading || body.length() > 0) {
                    out.add(new Section(title, body.toString()));
                }
                seenHeading = true;
                title = heading;
                body = new StringBuilder();
                // 标题行本身也可能带正文（如【资格要求】投标人须…），一并入段
                body.append(t).append('\n');
            } else {
                body.append(line).append('\n');
            }
        }
        out.add(new Section(title, body.toString()));
        return out;
    }

    static boolean hasHeadings(String text) {
        return sections(text).stream().anyMatch(s -> !s.title().isEmpty());
    }

    private static String headingOf(String line) {
        var bracket = BRACKET_HEADING.matcher(line);
        if (bracket.matches()) {
            return bracket.group(1).trim();
        }
        var chapter = CHAPTER_HEADING.matcher(line);
        if (chapter.matches() && line.length() <= 40) {
            return chapter.group(1).trim().isEmpty() ? line : chapter.group(1).trim();
        }
        return null;
    }

    static String quote(String sentence) {
        String q = sentence.replaceAll("\\s+", " ").trim();
        return q.length() > 120 ? q.substring(0, 120) : q;
    }
}
