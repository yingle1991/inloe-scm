package com.inloe.poc.video;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 混合切片器：优先按解析章节 + 说话人轮次合并语义，章节缺失或未覆盖的部分按时间窗兜底，
 * 不做机械固定 5 分钟切片。每个切片保留起止时间、说话人、关联关键帧、转写片段序号、模型版本与人工修订次数。
 */
@Component
public class VideoChunker {

    private record FrameRef(int seq, int timeMs) {
    }

    public List<VideoStore.ChunkDraft> chunk(List<VideoStore.SegmentDraft> segments,
            List<VideoStore.KeyframeDraft> keyframes, List<Map<String, Object>> chapters,
            String modelVersion, int manualRevision, VideoProperties props) {
        if (segments == null || segments.isEmpty()) {
            return List.of();
        }
        int minChars = props.chunkMinChars();
        int maxChars = props.chunkMaxChars();
        int maxChunks = props.maxChunks();
        List<VideoStore.ChunkDraft> out = new ArrayList<>();

        List<Map<String, Object>> normalizedChapters = new ArrayList<>();
        if (chapters != null) {
            for (Map<String, Object> ch : chapters) {
                int start = VideoJson.intVal(ch, "startMs", 0);
                int end = VideoJson.intVal(ch, "endMs", 0);
                if (end > start) {
                    normalizedChapters.add(ch);
                }
            }
        }
        normalizedChapters.sort((a, b) -> Integer.compare(
                VideoJson.intVal(a, "startMs", 0), VideoJson.intVal(b, "startMs", 0)));

        boolean[] covered = new boolean[segments.size()];
        if (normalizedChapters.isEmpty()) {
            List<Integer> all = new ArrayList<>();
            for (int i = 0; i < segments.size(); i++) {
                all.add(i);
            }
            emitIndices(segments, keyframes, all, "", "SEMANTIC", minChars, maxChars,
                    modelVersion, manualRevision, out, maxChunks);
        } else {
            for (Map<String, Object> ch : normalizedChapters) {
                if (out.size() >= maxChunks) {
                    break;
                }
                int start = VideoJson.intVal(ch, "startMs", 0);
                int end = VideoJson.intVal(ch, "endMs", Integer.MAX_VALUE);
                String title = ch.get("title") == null ? "章节" : String.valueOf(ch.get("title")).strip();
                List<Integer> idx = new ArrayList<>();
                for (int i = 0; i < segments.size(); i++) {
                    if (covered[i]) {
                        continue;
                    }
                    int segStart = segments.get(i).startMs();
                    if (segStart >= start && segStart < end) {
                        idx.add(i);
                        covered[i] = true;
                    }
                }
                if (idx.isEmpty()) {
                    continue;
                }
                emitIndices(segments, keyframes, idx, title, "CHAPTER", minChars, maxChars,
                        modelVersion, manualRevision, out, maxChunks);
            }
            // 章节未覆盖的片段按时间窗兜底（每窗约 60 秒）
            int i = 0;
            while (i < segments.size() && out.size() < maxChunks) {
                if (covered[i]) {
                    i++;
                    continue;
                }
                int windowStart = segments.get(i).startMs();
                List<Integer> idx = new ArrayList<>();
                int j = i;
                while (j < segments.size() && !covered[j] && segments.get(j).startMs() - windowStart < 60_000) {
                    covered[j] = true;
                    idx.add(j);
                    j++;
                }
                emitIndices(segments, keyframes, idx, "时间窗 " + VideoMockLibrary.fmt(windowStart),
                        "TIME", minChars, maxChars, modelVersion, manualRevision, out, maxChunks);
                i = j;
            }
        }
        return out.size() > maxChunks ? new ArrayList<>(out.subList(0, maxChunks)) : out;
    }

    private void emitIndices(List<VideoStore.SegmentDraft> segments, List<VideoStore.KeyframeDraft> keyframes,
            List<Integer> indices, String title, String baseKind, int minChars, int maxChars,
            String modelVersion, int manualRevision, List<VideoStore.ChunkDraft> out, int maxChunks) {
        List<Integer> buffer = new ArrayList<>();
        int bufLen = 0;
        String firstSpeaker = null;
        String lastSpeaker = null;
        boolean speakersDiffer = false;

        for (int index : indices) {
            if (out.size() >= maxChunks) {
                return;
            }
            VideoStore.SegmentDraft seg = segments.get(index);
            int segLen = seg.text() == null ? 0 : seg.text().length();
            boolean speakerChanged = lastSpeaker != null && seg.speaker() != null
                    && !lastSpeaker.equals(seg.speaker());
            if (!buffer.isEmpty() && (bufLen + segLen > maxChars || (speakerChanged && bufLen >= minChars))) {
                flush(segments, buffer, firstSpeaker, speakersDiffer, title, baseKind, keyframes,
                        modelVersion, manualRevision, out);
                buffer = new ArrayList<>();
                bufLen = 0;
                firstSpeaker = null;
                lastSpeaker = null;
                speakersDiffer = false;
            }
            if (firstSpeaker == null) {
                firstSpeaker = seg.speaker();
            } else if (seg.speaker() != null && !seg.speaker().equals(firstSpeaker)) {
                speakersDiffer = true;
            }
            if (seg.speaker() != null) {
                lastSpeaker = seg.speaker();
            }
            buffer.add(index);
            bufLen += segLen;
        }
        if (!buffer.isEmpty() && out.size() < maxChunks) {
            flush(segments, buffer, firstSpeaker, speakersDiffer, title, baseKind, keyframes,
                    modelVersion, manualRevision, out);
        }
    }

    private void flush(List<VideoStore.SegmentDraft> segments, List<Integer> buffer, String firstSpeaker,
            boolean speakersDiffer, String chapterTitle, String baseKind,
            List<VideoStore.KeyframeDraft> keyframes, String modelVersion, int manualRevision,
            List<VideoStore.ChunkDraft> out) {
        if (buffer.isEmpty()) {
            return;
        }
        VideoStore.SegmentDraft first = segments.get(buffer.get(0));
        VideoStore.SegmentDraft last = segments.get(buffer.get(buffer.size() - 1));
        int startMs = Math.max(0, first.startMs());
        int endMs = Math.max(startMs, last.endMs());
        StringBuilder text = new StringBuilder();
        for (int index : buffer) {
            VideoStore.SegmentDraft seg = segments.get(index);
            if (text.length() > 0) {
                text.append('\n');
            }
            if (seg.speaker() != null && !seg.speaker().isBlank()) {
                text.append(seg.speaker()).append("：");
            }
            text.append(seg.text() == null ? "" : seg.text().strip());
        }
        String kind;
        String title;
        if ("TIME".equals(baseKind)) {
            kind = "TIME";
            title = chapterTitle;
        } else if ("SEMANTIC".equals(baseKind)) {
            kind = speakersDiffer ? "SEMANTIC" : "SPEAKER";
            title = speakersDiffer ? "内容切片" : "内容切片 · " + safe(firstSpeaker);
        } else {
            kind = speakersDiffer ? "CHAPTER" : "SPEAKER";
            String base = chapterTitle == null || chapterTitle.isBlank() ? "章节" : chapterTitle;
            title = speakersDiffer ? base : base + " · " + safe(firstSpeaker);
        }
        String speaker = speakersDiffer ? null : firstSpeaker;
        FrameRef frame = nearestKeyframe(keyframes, startMs);
        out.add(new VideoStore.ChunkDraft(kind, VideoJson.cut(title, 120), text.toString(), startMs, endMs,
                speaker, frame == null ? null : frame.seq(), frame == null ? null : frame.timeMs(),
                buffer.get(0), modelVersion, manualRevision));
    }

    private static String safe(String speaker) {
        return speaker == null || speaker.isBlank() ? "未标注说话人" : speaker;
    }

    private static FrameRef nearestKeyframe(List<VideoStore.KeyframeDraft> keyframes, int startMs) {
        if (keyframes == null || keyframes.isEmpty()) {
            return null;
        }
        FrameRef best = null;
        int bestDist = Integer.MAX_VALUE;
        for (int i = 0; i < keyframes.size(); i++) {
            int dist = Math.abs(keyframes.get(i).timeMs() - startMs);
            if (dist < bestDist) {
                bestDist = dist;
                best = new FrameRef(i, keyframes.get(i).timeMs());
            }
        }
        return best;
    }
}
