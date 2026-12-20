package com.inloe.poc.video;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class VideoRetrieverTest {

    private final VideoRetriever retriever = new VideoRetriever();

    @Test
    void returnsTimestampedChunkAndSkipsTranscriptCoveredByChunk() {
        VideoStore.Chunk chunk = VideoTestFixtures.chunk("vid_1");
        VideoStore.Segment segment = VideoTestFixtures.segment("seg_1", "vid_1", 0, 60000, 90000, "张总",
                "会议决定建立周度风险清单，由各条线负责人每周五中午前更新并及时上报。");
        VideoStore.Keyframe keyframe = VideoTestFixtures.keyframe("kf_1", "vid_1", 1, 60000,
                "PPT · 决议与行动分工：周度风险清单", "画面展示风险清单", "决议与行动分工");

        List<VideoRetriever.Match> matches = retriever.search("周度风险清单", List.of(chunk),
                List.of(segment), List.of(keyframe), 5);

        assertThat(matches).isNotEmpty();
        assertThat(matches.get(0).kind()).isEqualTo("chunk");
        assertThat(matches.get(0).assetId()).isEqualTo("vid_1");
        assertThat(matches.get(0).startMs()).isEqualTo(60000);
        assertThat(matches.get(0).endMs()).isEqualTo(90000);
        assertThat(matches.get(0).keyframeSeq()).isEqualTo(1);
        assertThat(matches.get(0).keyframeTimeMs()).isEqualTo(60000);
        assertThat(matches.get(0).score()).isGreaterThan(0);
        assertThat(matches).noneMatch(m -> "transcript".equals(m.kind()));
        assertThat(matches).anyMatch(m -> "keyframe".equals(m.kind()));
    }

    @Test
    void returnsTranscriptWhenNoChunkCoversIt() {
        VideoStore.Segment segment = VideoTestFixtures.segment("seg_2", "vid_1", 1, 120000, 130000,
                "李经理", "回款周期拉长需要关注现金流。");

        List<VideoRetriever.Match> matches = retriever.search("现金流", List.of(), List.of(segment),
                List.of(), 3);

        assertThat(matches).hasSize(1);
        assertThat(matches.get(0).kind()).isEqualTo("transcript");
        assertThat(matches.get(0).speaker()).isEqualTo("李经理");
        assertThat(matches.get(0).startMs()).isEqualTo(120000);
        assertThat(matches.get(0).refId()).isEqualTo("seg_2");
    }

    @Test
    void respectsTopKAndEmptyInputs() {
        List<VideoStore.Keyframe> frames = List.of(
                VideoTestFixtures.keyframe("kf_a", "vid_1", 0, 1000, "风险清单 A", "A", "A"),
                VideoTestFixtures.keyframe("kf_b", "vid_1", 1, 2000, "风险清单 B", "B", "B"),
                VideoTestFixtures.keyframe("kf_c", "vid_1", 2, 3000, "风险清单 C", "C", "C"));

        assertThat(retriever.search("风险清单", List.of(), List.of(), frames, 2)).hasSize(2);
        assertThat(retriever.search("", List.of(), List.of(), frames, 5)).isEmpty();
        assertThat(retriever.search("毫无匹配的词", List.of(), List.of(), frames, 5)).isEmpty();
    }

    @Test
    void tokensMixAsciiWordsAndCjkBigrams() {
        List<String> tokens = VideoRetriever.tokens("H.264 转码 风险清单");
        assertThat(tokens).contains("264", "转码", "风险", "险清", "清单");
    }

    @Test
    void longerTextIsNormalizedDown() {
        double shortScore = VideoRetriever.normalize(5.0, "短文本", 1.0);
        double longScore = VideoRetriever.normalize(5.0, "长".repeat(2000), 1.0);
        assertThat(shortScore).isGreaterThan(longScore);
    }
}
