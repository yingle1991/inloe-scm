package com.inloe.poc.video;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class VideoChunkerTest {

    private final VideoChunker chunker = new VideoChunker();
    private final VideoProperties props = VideoProperties.defaults();

    @Test
    void chapterChunksCarryTimesSpeakerKeyframeAndRevision() {
        List<VideoStore.SegmentDraft> segments = List.of(
                new VideoStore.SegmentDraft(0, 5000, "主持人", "开场介绍本次会议背景。", "MOCK"),
                new VideoStore.SegmentDraft(5000, 10000, "张总", "通报上阶段整体情况。", "MOCK"),
                new VideoStore.SegmentDraft(10000, 15000, "张总", "会议决定建立风险清单。", "MOCK"),
                new VideoStore.SegmentDraft(70000, 75000, "李经理", "补充说明回款台账安排。", "MOCK"));
        List<VideoStore.KeyframeDraft> keyframes = List.of(
                new VideoStore.KeyframeDraft(3000, null, "PPT 开场", "开场画面", "开场", "MOCK"),
                new VideoStore.KeyframeDraft(70000, null, "PPT 回款", "回款画面", "回款", "MOCK"));
        List<Map<String, Object>> chapters = List.of(
                Map.of("title", "开场与通报", "summary", "开场", "startMs", 0, "endMs", 60000));

        List<VideoStore.ChunkDraft> chunks = chunker.chunk(segments, keyframes, chapters,
                "LLM:qwen-max", 2, props);

        assertThat(chunks).hasSize(2);
        VideoStore.ChunkDraft first = chunks.get(0);
        assertThat(first.kind()).isEqualTo("CHAPTER");
        assertThat(first.title()).isEqualTo("开场与通报");
        assertThat(first.speaker()).isNull();
        assertThat(first.startMs()).isEqualTo(0);
        assertThat(first.endMs()).isEqualTo(15000);
        assertThat(first.text()).contains("主持人：开场介绍本次会议背景。").contains("张总：会议决定建立风险清单。");
        assertThat(first.keyframeSeq()).isEqualTo(0);
        assertThat(first.keyframeTimeMs()).isEqualTo(3000);
        assertThat(first.transcriptSeq()).isEqualTo(0);
        assertThat(first.modelVersion()).isEqualTo("LLM:qwen-max");
        assertThat(first.manualRevision()).isEqualTo(2);

        VideoStore.ChunkDraft fallback = chunks.get(1);
        assertThat(fallback.kind()).isEqualTo("TIME");
        assertThat(fallback.title()).isEqualTo("时间窗 01:10");
        assertThat(fallback.speaker()).isEqualTo("李经理");
        assertThat(fallback.startMs()).isEqualTo(70000);
        assertThat(fallback.keyframeSeq()).isEqualTo(1);
        assertThat(fallback.transcriptSeq()).isEqualTo(3);
    }

    @Test
    void splitsBySpeakerWhenBufferReachesMinChars() {
        VideoProperties small = new VideoProperties(true, "mock", "", "", "", "", "", false, 0, 0, true,
                0, 0, 0, 10, 40, 100, 0, 0, 0, 0, "", "");
        List<VideoStore.SegmentDraft> segments = List.of(
                new VideoStore.SegmentDraft(0, 4000, "甲", "第一段发言内容比较长共有十二个字。", "MOCK"),
                new VideoStore.SegmentDraft(4000, 8000, "乙", "第二段发言内容。", "MOCK"));
        List<VideoStore.KeyframeDraft> keyframes = List.of(
                new VideoStore.KeyframeDraft(1000, null, "OCR", "画面", "开场", "MOCK"));

        List<VideoStore.ChunkDraft> chunks = chunker.chunk(segments, keyframes, List.of(), "EXTRACTIVE", 0,
                small);

        assertThat(chunks).hasSize(2);
        assertThat(chunks.get(0).kind()).isEqualTo("SPEAKER");
        assertThat(chunks.get(0).title()).isEqualTo("内容切片 · 甲");
        assertThat(chunks.get(0).speaker()).isEqualTo("甲");
        assertThat(chunks.get(1).speaker()).isEqualTo("乙");
    }

    @Test
    void capsChunksAtMaxChunksAndHandlesEmptySegments() {
        assertThat(chunker.chunk(List.of(), List.of(), List.of(), "v", 0, props)).isEmpty();

        VideoProperties capped = new VideoProperties(true, "mock", "", "", "", "", "", false, 0, 0, true,
                0, 0, 0, 1, 10, 1, 0, 0, 0, 0, "", "");
        List<VideoStore.SegmentDraft> segments = List.of(
                new VideoStore.SegmentDraft(0, 4000, "甲", "一", "MOCK"),
                new VideoStore.SegmentDraft(4000, 8000, "乙", "二", "MOCK"),
                new VideoStore.SegmentDraft(8000, 12000, "丙", "三", "MOCK"));

        List<VideoStore.ChunkDraft> chunks = chunker.chunk(segments, List.of(), List.of(), "v", 0, capped);

        assertThat(chunks).hasSize(1);
    }

    @Test
    void chapterBoundariesOverrideTimeWindowsWhenFullyCovered() {
        List<VideoStore.SegmentDraft> segments = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            segments.add(new VideoStore.SegmentDraft(i * 5000, i * 5000 + 4000, "讲师", "知识点" + i, "MOCK"));
        }
        List<Map<String, Object>> chapters = List.of(
                Map.of("title", "上半场", "startMs", 0, "endMs", 10000),
                Map.of("title", "下半场", "startMs", 10000, "endMs", 30000));

        List<VideoStore.ChunkDraft> chunks = chunker.chunk(segments, List.of(), chapters, "v", 0, props);

        assertThat(chunks).extracting(VideoStore.ChunkDraft::kind).containsOnly("SPEAKER");
        assertThat(chunks).extracting(VideoStore.ChunkDraft::title)
                .containsExactly("上半场 · 讲师", "下半场 · 讲师");
    }
}
