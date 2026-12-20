package com.inloe.poc.video;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 旁路字幕解析：支持 SRT / WebVTT / 纯文本 TXT。
 * TXT 无时间轴时返回 startMs=-1，由管线按视频时长均匀分配时间点并推断说话人。
 */
public final class VideoSubtitleParser {

    public record ParsedSegment(int startMs, int endMs, String speaker, String text) {
    }

    private static final Pattern SPEAKER = Pattern.compile(
            "^\\s*(?:\\[|【)?([\\u4e00-\\u9fa5A-Za-z0-9_]{1,8})(?:\\]|】)?\\s*[:：]\\s*(.+)$");
    private static final Pattern TIME_LINE = Pattern.compile(
            "^(\\d{1,2}:)?(\\d{1,2}):(\\d{1,2})[,.](\\d{1,3})\\s*-->\\s*(\\d{1,2}:)?(\\d{1,2}):(\\d{1,2})[,.](\\d{1,3})");

    private VideoSubtitleParser() {
    }

    public static List<ParsedSegment> parse(String content, String filename) {
        if (content == null || content.isBlank()) {
            return List.of();
        }
        String text = content.replace("\uFEFF", "").replace("\r\n", "\n").replace('\r', '\n');
        String lower = filename == null ? "" : filename.toLowerCase(Locale.ROOT);
        boolean timed = lower.endsWith(".srt") || lower.endsWith(".vtt")
                || text.contains("-->");
        if (!timed) {
            return parsePlainText(text);
        }
        return parseTimed(text);
    }

    /** 纯文本：每行或每个句号/问号/感叹号切分，允许“说话人：内容”或“[说话人] 内容”前缀。 */
    static List<ParsedSegment> parsePlainText(String text) {
        List<ParsedSegment> out = new ArrayList<>();
        for (String rawLine : text.split("\n")) {
            String line = rawLine.strip();
            if (line.isEmpty()) {
                continue;
            }
            String speaker = null;
            String body = line;
            Matcher m = SPEAKER.matcher(line);
            if (m.matches() && !looksLikeMeta(m.group(1))) {
                speaker = m.group(1).strip();
                body = m.group(2).strip();
            }
            if (body.isEmpty()) {
                continue;
            }
            // 无标点的长段落按句切分，避免单段过长
            String[] sentences = body.split("(?<=[。！？!?；;])");
            String currentSpeaker = speaker;
            for (String sentence : sentences) {
                String s = sentence.strip();
                if (s.isEmpty()) {
                    continue;
                }
                String innerSpeaker = currentSpeaker;
                String innerBody = s;
                Matcher sm = SPEAKER.matcher(s);
                if (sm.matches() && !looksLikeMeta(sm.group(1))) {
                    innerSpeaker = sm.group(1).strip();
                    innerBody = sm.group(2).strip();
                }
                out.add(new ParsedSegment(-1, -1, innerSpeaker, innerBody));
                currentSpeaker = innerSpeaker;
            }
        }
        return out;
    }

    static List<ParsedSegment> parseTimed(String text) {
        List<ParsedSegment> out = new ArrayList<>();
        String[] lines = text.split("\n");
        int i = 0;
        while (i < lines.length) {
            String line = lines[i].strip();
            Matcher tm = TIME_LINE.matcher(line);
            if (!tm.find()) {
                i++;
                continue;
            }
            int startMs = toMs(tm.group(1), tm.group(2), tm.group(3), tm.group(4));
            int endMs = toMs(tm.group(5), tm.group(6), tm.group(7), tm.group(8));
            i++;
            List<String> textLines = new ArrayList<>();
            while (i < lines.length) {
                String next = lines[i].strip();
                if (next.isEmpty()) {
                    i++;
                    break;
                }
                if (TIME_LINE.matcher(next).find()) {
                    break;
                }
                if (next.matches("^\\d{1,6}$") && i + 1 < lines.length
                        && TIME_LINE.matcher(lines[i + 1].strip()).find()) {
                    break;
                }
                if (next.startsWith("WEBVTT") || next.startsWith("NOTE")) {
                    i++;
                    continue;
                }
                textLines.add(stripTags(next));
                i++;
            }
            String joined = String.join(" ", textLines).strip();
            if (joined.isEmpty()) {
                continue;
            }
            String speaker = null;
            String body = joined;
            Matcher sm = SPEAKER.matcher(joined);
            if (sm.matches() && !looksLikeMeta(sm.group(1))) {
                speaker = sm.group(1).strip();
                body = sm.group(2).strip();
            }
            if (endMs < startMs) {
                endMs = startMs;
            }
            out.add(new ParsedSegment(startMs, endMs, speaker, body));
        }
        return out;
    }

    private static String stripTags(String value) {
        return value.replaceAll("<[^>]+>", "").replace("&nbsp;", " ")
                .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").strip();
    }

    private static final java.util.Set<String> META_WORDS = java.util.Set.of(
            "会议决定", "决定", "行动项", "重点", "总结", "注意", "说明", "备注", "提示", "时间", "地点",
            "主题", "背景", "目标", "问题", "步骤", "原则", "核心", "亮点", "风险", "计划", "下一步",
            "常见问题", "结论", "内容", "议程", "议题", "方案");

    private static boolean looksLikeMeta(String word) {
        return word.matches("(?i)note|webvtt|cue|warning|style|region")
                || word.matches("\\d+") || word.matches("(?i)stage\\s*\\d*|scene\\s*\\d*")
                || META_WORDS.contains(word);
    }

    static int toMs(String hours, String minutes, String seconds, String millis) {
        int h = hours == null ? 0 : Integer.parseInt(hours.replace(":", ""));
        int m = Integer.parseInt(minutes);
        int s = Integer.parseInt(seconds);
        String ms = (millis + "000").substring(0, 3);
        return h * 3_600_000 + m * 60_000 + s * 1000 + Integer.parseInt(ms);
    }
}
