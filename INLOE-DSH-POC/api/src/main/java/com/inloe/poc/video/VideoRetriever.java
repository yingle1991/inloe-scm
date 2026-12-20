package com.inloe.poc.video;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * 本地多模态检索：对知识切片、转写片段、关键帧 OCR/画面理解做字词级相关性打分，
 * 返回带视频时间点的命中，供站内检索、问答引用与数字员工工具复用。
 * 说明：POC 采用词法打分（中文二元组 + 英文/数字词 + 整句命中加权），不依赖外部向量库。
 */
@Component
public class VideoRetriever {

    private static final Pattern ASCII_WORD = Pattern.compile("[a-z0-9_]{2,}");
    private static final Pattern CJK_RUN = Pattern.compile("[\\u4e00-\\u9fa5]+");
    private static final Pattern PUNCT = Pattern.compile("[\\s，。！？、；：,.!?;:\"'“”‘’（）()\\[\\]【】《》<>—\\-…]+");

    public record Match(String assetId, String kind, String refId, String title, String text, String quote,
            int startMs, int endMs, String speaker, Integer keyframeSeq, Integer keyframeTimeMs, double score) {
    }

    public List<Match> search(String query, List<VideoStore.Chunk> chunks, List<VideoStore.Segment> segments,
            List<VideoStore.Keyframe> keyframes, int topK) {
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) {
            return List.of();
        }
        List<String> tokens = tokens(q);
        String cleaned = PUNCT.matcher(q.toLowerCase(Locale.ROOT)).replaceAll("");
        double rawBest = score(q.toLowerCase(Locale.ROOT), cleaned, tokens, q);
        if (tokens.isEmpty() || rawBest <= 0) {
            return List.of();
        }
        List<Candidate> candidates = new ArrayList<>();
        if (chunks != null) {
            for (VideoStore.Chunk chunk : chunks) {
                String text = (chunk.title() == null ? "" : chunk.title() + "\n") + chunk.text();
                double raw = score(q.toLowerCase(Locale.ROOT), cleaned, tokens, text);
                if (raw > 0) {
                    candidates.add(new Candidate(new Match(chunk.assetId(), "chunk", chunk.chunkId(),
                            chunk.title() == null ? "知识切片" : chunk.title(), chunk.text(),
                            VideoJson.cut(chunk.text(), 180), chunk.startMs(), chunk.endMs(), chunk.speaker(),
                            chunk.keyframeSeq(), chunk.keyframeTimeMs(), normalize(raw, text, 1.2))));
                }
            }
        }
        if (segments != null) {
            for (VideoStore.Segment seg : segments) {
                String text = (seg.speaker() == null ? "" : seg.speaker() + "：") + seg.text();
                double raw = score(q.toLowerCase(Locale.ROOT), cleaned, tokens, text);
                if (raw > 0) {
                    candidates.add(new Candidate(new Match(seg.assetId(), "transcript", seg.segmentId(),
                            seg.speaker() == null ? "转写片段" : seg.speaker(), seg.text(),
                            VideoJson.cut(seg.text(), 180), seg.startMs(), seg.endMs(), seg.speaker(),
                            null, null, normalize(raw, text, 0.9))));
                }
            }
        }
        if (keyframes != null) {
            for (VideoStore.Keyframe frame : keyframes) {
                String text = (frame.sceneLabel() == null ? "" : frame.sceneLabel() + "\n")
                        + (frame.ocrText() == null ? "" : frame.ocrText() + "\n")
                        + (frame.caption() == null ? "" : frame.caption());
                double raw = score(q.toLowerCase(Locale.ROOT), cleaned, tokens, text);
                if (raw > 0) {
                    candidates.add(new Candidate(new Match(frame.assetId(), "keyframe", frame.keyframeId(),
                            frame.sceneLabel() == null ? "关键帧" : frame.sceneLabel(),
                            text.strip(), VideoJson.cut(frame.ocrText() == null ? frame.caption() : frame.ocrText(), 180),
                            frame.timeMs(), frame.timeMs(), null, frame.seq(), frame.timeMs(),
                            normalize(raw, text, 0.95))));
                }
            }
        }
        candidates.sort((a, b) -> {
            int cmp = Double.compare(b.match().score(), a.match().score());
            if (cmp != 0) {
                return cmp;
            }
            cmp = Integer.compare(a.match().startMs(), b.match().startMs());
            return cmp != 0 ? cmp : a.match().kind().compareTo(b.match().kind());
        });
        List<Match> out = new ArrayList<>();
        for (Candidate candidate : candidates) {
            if (out.size() >= topK) {
                break;
            }
            Match m = candidate.match();
            if ("transcript".equals(m.kind()) && coveredBySelectedChunk(m, out)) {
                continue;
            }
            out.add(m);
        }
        return out;
    }

    private static boolean coveredBySelectedChunk(Match segment, List<Match> selected) {
        for (Match s : selected) {
            if (!"chunk".equals(s.kind()) || !s.assetId().equals(segment.assetId())) {
                continue;
            }
            if (segment.startMs() >= s.startMs() && segment.endMs() <= s.endMs()
                    && s.text() != null && segment.text() != null && s.text().contains(segment.text().strip())) {
                return true;
            }
        }
        return false;
    }

    private record Candidate(Match match) {
    }

    static double score(String lowerQuery, String cleanedQuery, List<String> tokens, String text) {
        if (text == null || text.isBlank()) {
            return 0;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        double raw = 0;
        for (String token : tokens) {
            if (lower.contains(token)) {
                raw += token.length() >= 2 ? 1.0 : 0.4;
            }
        }
        if (cleanedQuery.length() >= 2 && lower.contains(cleanedQuery)) {
            raw += 4.0;
        }
        return raw;
    }

    static double normalize(double raw, String text, double weight) {
        return raw * weight / (1.0 + Math.log10(1.0 + text.length() / 150.0));
    }

    static List<String> tokens(String query) {
        String q = query.toLowerCase(Locale.ROOT);
        Set<String> set = new LinkedHashSet<>();
        Matcher ascii = ASCII_WORD.matcher(q);
        while (ascii.find()) {
            set.add(ascii.group());
        }
        Matcher cjk = CJK_RUN.matcher(q);
        while (cjk.find()) {
            String run = cjk.group();
            if (run.length() == 1) {
                set.add(run);
            }
            for (int i = 0; i + 1 < run.length(); i++) {
                set.add(run.substring(i, i + 2));
            }
        }
        return new ArrayList<>(set);
    }
}
