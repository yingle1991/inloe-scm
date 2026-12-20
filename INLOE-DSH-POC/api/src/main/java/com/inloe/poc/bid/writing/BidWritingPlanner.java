package com.inloe.poc.bid.writing;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 格式优先目录规划：先在招标文件文本块中定位“投标文件格式 / 投标文件组成”等章节并拆章，
 * 命中模板关键词的章标记为 locked_template（生成时原文复制），其余为 locked_outline（模型扩写）；
 * 未识别到格式时回退到通用投标文件结构并标记待人工确认。
 */
public final class BidWritingPlanner {

    private static final Pattern FORMAT_HEADING = Pattern.compile(
            "(?i)(第[一二三四五六七八九十百\\d]+(?:章|部分)\\s*)?"
                    + "(响应文件格式|投标文件格式|响应性文件格式|响应性文件|附件格式|投标文件组成|响应文件组成)");
    private static final Pattern SECTION_TEXT = Pattern.compile(
            "(?:响应文件格式|投标文件格式|响应性文件|附件格式|投标文件组成|响应文件组成)");
    private static final Pattern MAJOR_HEADING = Pattern.compile("^第[一二三四五六七八九十百\\d]+(?:章|部分)\\s*");
    private static final Pattern NUMBER_PREFIX = Pattern.compile(
            "^(?:第[一二三四五六七八九十百\\d]+章\\s*|[一二三四五六七八九十]+[、．.]\\s*|"
                    + "\\d+(?:\\.\\d+)*[、．.]?\\s*)");
    private static final Pattern CHAPTER_LINE = Pattern.compile(
            "^(?:第[一二三四五六七八九十百\\d]+[章部分]\\s*|[一二三四五六七八九十]+[、．.]\\s*|"
                    + "\\d+[、．.]\\s*|附件\\s*\\d+[：:.、\\s]*).{2,60}$");
    private static final Set<String> TEMPLATE_KEYWORDS = Set.of(
            "投标函", "报价表", "报价", "法定代表人", "授权", "委托书", "承诺", "声明",
            "偏离表", "证明", "附件", "格式");
    private static final Set<String> OUTLINE_KEYWORDS = Set.of(
            "技术响应", "商务响应", "资格", "实施方案", "服务方案", "技术方案");
    private static final Set<String> TEMPLATE_BODY_KEYWORDS = Set.of(
            "致：", "致:", "我方", "投标总价", "人民币", "____", "（大写）", "签字", "盖章");
    private static final Set<String> TABLE_HEADERS = Set.of(
            "分类", "序号", "附件", "备注", "内容", "名称", "项目", "文件", "说明");

    private BidWritingPlanner() {
    }

    public record OutlineChapter(String title, String chapterType, int targetWords, String brief,
            String templateSource, String templateLocator, boolean needsReview) {
    }

    public record Outline(List<OutlineChapter> chapters, String source, String notes, boolean needsReview) {
    }

    private static final class Candidate {
        final String title;
        final String locator;
        final StringBuilder body = new StringBuilder();

        Candidate(String title, String locator) {
            this.title = title;
            this.locator = locator;
        }
    }

    public static Outline plan(List<Map<String, Object>> tenderBlocks, int defaultTargetWords, int maxChapters) {
        List<Map<String, Object>> blocks = tenderBlocks == null ? List.of() : tenderBlocks;
        int start = -1;
        for (int i = 0; i < blocks.size(); i++) {
            Map<String, Object> b = blocks.get(i);
            String text = str(b.get("text")).strip();
            String section = str(b.get("section"));
            if (FORMAT_HEADING.matcher(text).find() || SECTION_TEXT.matcher(section).find()) {
                start = i;
                break;
            }
        }
        if (start < 0) {
            return fallback(defaultTargetWords,
                    "未在招标文件中识别到明确的投标文件格式/投标文件组成章节，已按通用投标文件结构生成建议目录，请人工确认后生成。");
        }
        String startSection = str(blocks.get(start).get("section"));
        String startChapter = str(blocks.get(start).get("chapter"));
        List<Candidate> candidates = new ArrayList<>();
        for (int i = start + 1; i < blocks.size(); i++) {
            Map<String, Object> b = blocks.get(i);
            String kind = str(b.get("kind"));
            String text = str(b.get("text")).strip();
            if (text.isEmpty()) {
                continue;
            }
            String section = str(b.get("section"));
            String chapter = str(b.get("chapter"));
            if ("heading".equals(kind)) {
                int level = b.get("level") instanceof Number n ? n.intValue() : 9;
                boolean sectionChanged = !startSection.isBlank() && !section.isBlank() && !startSection.equals(section);
                boolean major = MAJOR_HEADING.matcher(text).find();
                if (major || (sectionChanged && level <= 3) || (!startChapter.isBlank() && !chapter.isBlank()
                        && !startChapter.equals(chapter))) {
                    break;
                }
            }
            String locator = str(b.get("locator"));
            if ("table_row".equals(kind)) {
                Candidate c = tableCandidate(text, locator);
                if (c != null) {
                    candidates.add(c);
                }
                continue;
            }
            if ("heading".equals(kind) || "para".equals(kind)) {
                String title = cleanTitle(text);
                if (("heading".equals(kind) && validTitle(title))
                        || ("para".equals(kind) && CHAPTER_LINE.matcher(text).matches() && validTitle(title))) {
                    candidates.add(new Candidate(title, locator));
                } else if (!candidates.isEmpty() && text.length() <= 300) {
                    Candidate last = candidates.get(candidates.size() - 1);
                    if (last.body.length() < 30000) {
                        if (last.body.length() > 0) {
                            last.body.append(' ');
                        }
                        last.body.append(text);
                    }
                }
            }
        }
        List<OutlineChapter> chapters = new ArrayList<>();
        Map<String, Boolean> seen = new LinkedHashMap<>();
        for (Candidate c : candidates) {
            if (seen.putIfAbsent(c.title, Boolean.TRUE) != null) {
                continue;
            }
            String type = classify(c.title);
            String body = c.body.toString().strip();
            boolean needsReview = false;
            String brief = "来源：招标文件格式章节";
            if ("locked_template".equals(type)) {
                brief = "来源：招标文件格式章节；按招标原文复制，不自由扩写。";
                if (!validTemplateText(body)) {
                    needsReview = true;
                    brief += " 未识别到完整模板正文，生成前需补充原文或人工编辑。";
                }
            } else {
                brief = "来源：招标文件目录；按招标要求、评分项与已确认事实扩写。";
            }
            chapters.add(new OutlineChapter(c.title, type,
                    "locked_template".equals(type) ? 0 : defaultTargetWords, brief,
                    "locked_template".equals(type) ? body : "", c.locator, needsReview));
            if (chapters.size() >= Math.max(1, maxChapters)) {
                break;
            }
        }
        if (chapters.isEmpty()) {
            return fallback(defaultTargetWords,
                    "识别到格式章节但未能拆分出明确目录，已按通用投标文件结构生成建议目录，请人工确认后生成。");
        }
        boolean anyReview = chapters.stream().anyMatch(OutlineChapter::needsReview);
        String notes = "目录来源：招标文件格式章节（" + startSection + (startSection.isBlank()
                ? str(blocks.get(start).get("chapter")) : "") + "）；模板章 "
                + chapters.stream().filter(c -> "locked_template".equals(c.chapterType())).count()
                + " 个，扩写章 " + chapters.stream().filter(c -> "locked_outline".equals(c.chapterType())).count()
                + " 个。" + (anyReview ? "存在缺少原文模板的格式章，请人工确认。" : "");
        return new Outline(chapters, "tender_format", notes, anyReview);
    }

    public static Outline fallback(int defaultTargetWords, String notes) {
        List<OutlineChapter> chapters = List.of(
                new OutlineChapter("投标函及投标承诺", "locked_outline", defaultTargetWords,
                        "通用建议章节：说明投标意愿、对招标文件的响应承诺与有效期。", "", "通用目录", true),
                new OutlineChapter("资格审查资料", "locked_outline", defaultTargetWords,
                        "通用建议章节：按资格要求整理营业执照、资质、信誉等证明材料说明。", "", "通用目录", true),
                new OutlineChapter("商务响应与报价说明", "locked_outline", defaultTargetWords,
                        "通用建议章节：说明报价口径、商务条款响应与合同关键条款确认。", "", "通用目录", true),
                new OutlineChapter("技术方案与服务实施", "locked_outline", defaultTargetWords,
                        "通用建议章节：描述项目理解、总体实施思路、关键任务执行方案与质量控制。", "", "通用目录", true),
                new OutlineChapter("服务保障与交付承诺", "locked_outline", defaultTargetWords,
                        "通用建议章节：说明组织人员保障、进度质量保障、资料归档与售后承诺。", "", "通用目录", true));
        return new Outline(chapters, "fallback", notes, true);
    }

    public static String classify(String title) {
        String t = title == null ? "" : title;
        for (String keyword : OUTLINE_KEYWORDS) {
            if (t.contains(keyword)) {
                return "locked_outline";
            }
        }
        for (String keyword : TEMPLATE_KEYWORDS) {
            if (t.contains(keyword)) {
                return "locked_template";
            }
        }
        return "locked_outline";
    }

    public static boolean validTemplateText(String text) {
        if (text == null || text.strip().length() < 20) {
            return false;
        }
        String body = text.strip();
        for (String keyword : TEMPLATE_BODY_KEYWORDS) {
            if (body.contains(keyword)) {
                return true;
            }
        }
        return body.length() >= 120;
    }

    private static Candidate tableCandidate(String text, String locator) {
        String[] cells = text.split("\\s*[|｜]\\s*");
        if (cells.length < 2) {
            return null;
        }
        String first = cells[0].strip();
        String second = cells[1].strip();
        if (first.isEmpty() || first.length() > 40 || second.isEmpty()) {
            return null;
        }
        boolean attachment = first.matches("附件\\s*\\d+.*");
        if (!attachment && (TABLE_HEADERS.contains(first) || first.endsWith("分类") || first.endsWith("类别"))) {
            return null;
        }
        String title = first;
        if (attachment) {
            title = first + " " + second;
        }
        if (!validTitle(title) || second.contains("文件内容描述")) {
            return null;
        }
        Candidate c = new Candidate(title, locator);
        c.body.append("招标文件要求：").append(second);
        for (int i = 2; i < cells.length; i++) {
            if (!cells[i].isBlank()) {
                c.body.append("；").append(cells[i].strip());
            }
        }
        return c;
    }

    private static String cleanTitle(String raw) {
        String title = NUMBER_PREFIX.matcher(raw.strip()).replaceFirst("").strip();
        title = title.replaceAll("[：:。；;，,]+$", "").strip();
        return title;
    }

    private static boolean validTitle(String title) {
        if (title == null) {
            return false;
        }
        String t = title.strip();
        if (t.length() < 2 || t.length() > 60) {
            return false;
        }
        if (t.matches("[/\\\\._\\-—]+") || t.endsWith("。") || t.endsWith("；") || t.endsWith(";")) {
            return false;
        }
        int contractHits = 0;
        for (String k : List.of("甲方", "乙方", "交货", "损失", "违约", "承担")) {
            if (t.contains(k)) {
                contractHits++;
            }
        }
        return !(contractHits >= 2 && t.length() >= 18);
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
