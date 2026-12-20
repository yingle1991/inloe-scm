package com.inloe.poc.video;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * 确定性规则解析器：不依赖任何模型即可从转写与关键帧产出会议/培训结构化结论，
 * 同时作为 LLM 不可用或输出不合法时的降级路径（generator=EXTRACTIVE）。
 */
@Component
public class VideoExtractiveAnalyzer {

    public static final String PROMPT_VERSION = "video-extract/v1";

    private static final Pattern OWNER_BY = Pattern.compile(
            "由([\\u4e00-\\u9fa5A-Za-z0-9]{2,8}?)(?:负责|牵头|跟进|落实|统筹)");
    private static final Pattern OWNER_ROLE = Pattern.compile(
            "([\\u4e00-\\u9fa5]{1,3}(?:经理|总监|主任|部长|主管|老师|总|工))负责");
    private static final Pattern DUE = Pattern.compile(
            "(?:于|在)?((?:本周|下周)[一二三四五六日天]|本月底|下月底|本月内|下周|本周|\\d{1,2}月\\d{1,2}日)(前|之前)?");

    public VideoStore.AnalysisDraft analyze(String title, String category,
            List<VideoStore.SegmentDraft> segments, List<VideoStore.KeyframeDraft> keyframes,
            int durationSeconds) {
        String safeTitle = title == null || title.isBlank() ? "视频内容" : title.trim();
        String cat = VideoMockLibrary.normalizeCategory(category);
        String kind = "meeting".equals(cat) ? "MEETING" : "training".equals(cat) ? "TRAINING" : "GENERAL";
        List<VideoStore.SegmentDraft> segs = segments == null ? List.of() : segments;

        List<Map<String, Object>> chapters = buildChapters(cat, segs, durationSeconds);
        List<Map<String, Object>> decisions = buildDecisions(segs);
        List<Map<String, Object>> actions = buildActions(segs);
        List<Map<String, Object>> knowledgePoints = buildKnowledgePoints(cat, segs, chapters, decisions);
        List<Map<String, Object>> topics = buildTopics(chapters);
        List<Map<String, Object>> keyClips = buildKeyClips(cat, chapters, segs, decisions, actions);
        List<Map<String, Object>> quiz = buildQuiz(cat, knowledgePoints, chapters);
        String summary = buildSummary(safeTitle, cat, durationSeconds, segs, chapters, decisions, actions);

        return new VideoStore.AnalysisDraft(kind, summary,
                VideoJson.write(topics), VideoJson.write(chapters),
                VideoJson.write(knowledgePoints), VideoJson.write(actions),
                VideoJson.write(decisions), VideoJson.write(keyClips),
                VideoJson.write(quiz), "EXTRACTIVE", null, null, PROMPT_VERSION);
    }

    List<Map<String, Object>> buildChapters(String cat, List<VideoStore.SegmentDraft> segs, int durationSeconds) {
        List<String> titles = VideoMockLibrary.chapterTitles(cat);
        List<Map<String, Object>> out = new ArrayList<>();
        if (segs.isEmpty()) {
            int count = Math.min(titles.size(), 3);
            int total = Math.max(30, durationSeconds);
            for (int i = 0; i < count; i++) {
                Map<String, Object> ch = new LinkedHashMap<>();
                ch.put("title", titles.get(i));
                ch.put("summary", "本段围绕「" + titles.get(i) + "」展开。");
                ch.put("startMs", (int) ((long) i * total * 1000 / count));
                ch.put("endMs", (int) ((long) (i + 1) * total * 1000 / count));
                out.add(ch);
            }
            return out;
        }
        int count = Math.min(titles.size(), segs.size());
        for (int c = 0; c < count; c++) {
            int from = (int) ((long) c * segs.size() / count);
            int to = (int) ((long) (c + 1) * segs.size() / count);
            if (to <= from) {
                continue;
            }
            VideoStore.SegmentDraft first = segs.get(from);
            VideoStore.SegmentDraft last = segs.get(Math.max(from, to - 1));
            StringBuilder summary = new StringBuilder();
            for (int i = from; i < Math.min(to, from + 2); i++) {
                if (summary.length() > 0) {
                    summary.append(" ");
                }
                summary.append(segs.get(i).text());
            }
            Map<String, Object> ch = new LinkedHashMap<>();
            ch.put("title", titles.get(c));
            ch.put("summary", VideoJson.cut(summary.toString(), 160));
            ch.put("startMs", Math.max(0, first.startMs()));
            ch.put("endMs", Math.max(first.startMs() + 1000, last.endMs()));
            out.add(ch);
        }
        return out;
    }

    List<Map<String, Object>> buildDecisions(List<VideoStore.SegmentDraft> segs) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (VideoStore.SegmentDraft seg : segs) {
            String text = seg.text();
            if (text == null) {
                continue;
            }
            boolean hit = text.contains("会议决定") || text.contains("经研究决定")
                    || text.startsWith("决定：") || text.contains("一致同意") || text.contains("审批通过")
                    || text.contains("会议通过");
            if (!hit) {
                continue;
            }
            String decision = text.replaceFirst("^(会议决定|经研究决定|决定)[:：]\\s*", "").strip();
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("decision", VideoJson.cut(decision, 200));
            item.put("startMs", Math.max(0, seg.startMs()));
            item.put("endMs", Math.max(0, seg.endMs()));
            out.add(item);
            if (out.size() >= 10) {
                break;
            }
        }
        return out;
    }

    List<Map<String, Object>> buildActions(List<VideoStore.SegmentDraft> segs) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (VideoStore.SegmentDraft seg : segs) {
            String text = seg.text();
            if (text == null) {
                continue;
            }
            boolean explicit = text.contains("行动项") || text.contains("待办") || text.contains("跟进事项");
            boolean implicit = text.contains("负责") && (text.contains("前") || text.contains("完成")
                    || text.contains("提交") || text.contains("输出") || text.contains("推进")
                    || text.contains("梳理") || text.contains("落实") || text.contains("形成"));
            if (!explicit && !implicit) {
                continue;
            }
            // 会议决定类句子不重复计为行动项（除非同行同时含行动项）
            if (!explicit && text.contains("会议决定")) {
                continue;
            }
            String item = text.replaceFirst("^(行动项|待办|跟进事项)[:：]\\s*", "").strip();
            String owner = extractOwner(text);
            String dueDate = extractDueDate(text);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("item", VideoJson.cut(item, 200));
            row.put("owner", owner);
            row.put("dueDate", dueDate);
            row.put("startMs", Math.max(0, seg.startMs()));
            row.put("endMs", Math.max(0, seg.endMs()));
            out.add(row);
            if (out.size() >= 12) {
                break;
            }
        }
        return out;
    }

    static String extractOwner(String text) {
        Matcher role = OWNER_ROLE.matcher(text);
        if (role.find()) {
            return role.group(1);
        }
        Matcher by = OWNER_BY.matcher(text);
        if (by.find()) {
            String owner = by.group(1);
            if (owner.startsWith("各") || owner.contains("条线") || owner.contains("相关")) {
                return null;
            }
            return owner;
        }
        return null;
    }

    static String extractDueDate(String text) {
        Matcher m = DUE.matcher(text);
        if (m.find()) {
            return m.group(1) + (m.group(2) == null ? "" : m.group(2));
        }
        return null;
    }

    List<Map<String, Object>> buildKnowledgePoints(String cat, List<VideoStore.SegmentDraft> segs,
            List<Map<String, Object>> chapters, List<Map<String, Object>> decisions) {
        List<Map<String, Object>> out = new ArrayList<>();
        if ("meeting".equals(cat)) {
            for (Map<String, Object> d : decisions) {
                Map<String, Object> kp = new LinkedHashMap<>();
                String decision = String.valueOf(d.get("decision"));
                kp.put("title", VideoJson.cut(decision, 22));
                kp.put("detail", decision);
                kp.put("startMs", d.get("startMs"));
                out.add(kp);
            }
            return out;
        }
        String[] markers = {"重点", "核心", "关键", "步骤", "原则", "常见问题", "亮点", "总结", "概念", "注意"};
        for (VideoStore.SegmentDraft seg : segs) {
            String text = seg.text();
            if (text == null) {
                continue;
            }
            boolean hit = false;
            for (String marker : markers) {
                if (text.contains(marker)) {
                    hit = true;
                    break;
                }
            }
            if (!hit) {
                continue;
            }
            Map<String, Object> kp = new LinkedHashMap<>();
            kp.put("title", VideoJson.cut(text, 24));
            kp.put("detail", VideoJson.cut(text, 240));
            kp.put("startMs", Math.max(0, seg.startMs()));
            out.add(kp);
            if (out.size() >= 8) {
                break;
            }
        }
        if (out.isEmpty()) {
            for (Map<String, Object> ch : chapters) {
                Map<String, Object> kp = new LinkedHashMap<>();
                kp.put("title", String.valueOf(ch.get("title")));
                kp.put("detail", String.valueOf(ch.get("summary")));
                kp.put("startMs", ch.get("startMs"));
                out.add(kp);
            }
        }
        return out;
    }

    List<Map<String, Object>> buildTopics(List<Map<String, Object>> chapters) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> ch : chapters) {
            Map<String, Object> t = new LinkedHashMap<>();
            t.put("title", ch.get("title"));
            t.put("summary", ch.get("summary"));
            t.put("startMs", ch.get("startMs"));
            out.add(t);
        }
        return out;
    }

    List<Map<String, Object>> buildKeyClips(String cat, List<Map<String, Object>> chapters,
            List<VideoStore.SegmentDraft> segs, List<Map<String, Object>> decisions,
            List<Map<String, Object>> actions) {
        List<Map<String, Object>> out = new ArrayList<>();
        String reason = "meeting".equals(cat) ? "包含关键结论与行动分工"
                : "training".equals(cat) ? "核心知识点讲解" : "重点内容讲解";
        for (int i = 0; i < chapters.size() && out.size() < 4; i++) {
            Map<String, Object> ch = chapters.get(i);
            if (chapters.size() > 4 && i % 2 == 1 && out.size() >= 2) {
                continue;
            }
            int startMs = VideoJson.intVal(ch, "startMs", 0);
            int endMs = VideoJson.intVal(ch, "endMs", startMs + 30_000);
            if (endMs - startMs > 90_000) {
                endMs = startMs + 90_000;
            }
            if (endMs <= startMs) {
                endMs = startMs + 5_000;
            }
            Map<String, Object> clip = new LinkedHashMap<>();
            clip.put("title", ch.get("title") + "（精讲）");
            clip.put("startMs", startMs);
            clip.put("endMs", endMs);
            clip.put("reason", reason);
            out.add(clip);
        }
        if (out.isEmpty() && !segs.isEmpty()) {
            VideoStore.SegmentDraft first = segs.get(0);
            VideoStore.SegmentDraft last = segs.get(segs.size() - 1);
            Map<String, Object> clip = new LinkedHashMap<>();
            clip.put("title", "全片精讲");
            clip.put("startMs", Math.max(0, first.startMs()));
            clip.put("endMs", Math.max(first.startMs() + 5000, last.endMs()));
            clip.put("reason", reason);
            out.add(clip);
        }
        return out;
    }

    List<Map<String, Object>> buildQuiz(String cat, List<Map<String, Object>> knowledgePoints,
            List<Map<String, Object>> chapters) {
        List<Map<String, Object>> out = new ArrayList<>();
        if ("meeting".equals(cat)) {
            return out;
        }
        List<Map<String, Object>> source = knowledgePoints.isEmpty() ? chapters : knowledgePoints;
        String[] distractors = {
                "只需口头沟通即可，无需留存任何记录",
                "所有环节都可以在事后补办，不影响结果",
                "该部分内容与本次主题无关，可以忽略",
        };
        int count = 0;
        for (Map<String, Object> kp : source) {
            if (count >= 3) {
                break;
            }
            String detail = kp.get("detail") == null ? String.valueOf(kp.get("summary"))
                    : String.valueOf(kp.get("detail"));
            String title = kp.get("title") == null ? "本次内容" : String.valueOf(kp.get("title"));
            if (detail == null || detail.isBlank() || "null".equals(detail)) {
                continue;
            }
            Map<String, Object> q = new LinkedHashMap<>();
            q.put("question", "关于「" + VideoJson.cut(title, 24) + "」，下列说法正确的是？");
            List<String> options = new ArrayList<>();
            options.add("A. " + VideoJson.cut(detail, 80));
            options.add("B. " + distractors[count % distractors.length]);
            options.add("C. " + distractors[(count + 1) % distractors.length]);
            options.add("D. " + distractors[(count + 2) % distractors.length]);
            q.put("options", options);
            q.put("answer", "A");
            q.put("explanation", "视频原文指出：" + VideoJson.cut(detail, 120));
            q.put("startMs", kp.get("startMs"));
            out.add(q);
            count++;
        }
        return out;
    }

    String buildSummary(String title, String cat, int durationSeconds, List<VideoStore.SegmentDraft> segs,
            List<Map<String, Object>> chapters, List<Map<String, Object>> decisions,
            List<Map<String, Object>> actions) {
        List<String> chapterTitles = new ArrayList<>();
        for (Map<String, Object> ch : chapters) {
            chapterTitles.add(String.valueOf(ch.get("title")));
        }
        StringBuilder sb = new StringBuilder();
        sb.append("《").append(title).append("》");
        if (durationSeconds > 0) {
            sb.append("（时长约 ").append(durationSeconds).append(" 秒）");
        }
        sb.append("共 ").append(segs.size()).append(" 段发言，内容分为 ")
                .append(chapters.size()).append(" 个部分：").append(String.join("、", chapterTitles)).append("。");
        if (!decisions.isEmpty()) {
            sb.append("主要结论：").append(decisions.get(0).get("decision")).append("。");
        }
        if (!actions.isEmpty()) {
            sb.append("共识别 ").append(decisions.size()).append(" 项决定、")
                    .append(actions.size()).append(" 项行动项。");
        }
        return VideoJson.cut(sb.toString(), 600);
    }
}
