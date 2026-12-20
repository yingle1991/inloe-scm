package com.inloe.poc.video;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class VideoSubtitleParserTest {

    @Test
    void parsesSrtWithTimestampsAndSpeakers() {
        String srt = """
                1
                00:00:01,000 --> 00:00:04,500
                张总：会议开始，请各条线汇报进展。

                2
                00:00:05,000 --> 00:00:08,200
                李经理: 市场方面回款周期拉长。
                """;

        List<VideoSubtitleParser.ParsedSegment> segments = VideoSubtitleParser.parse(srt, "meeting.srt");

        assertThat(segments).hasSize(2);
        assertThat(segments.get(0).startMs()).isEqualTo(1000);
        assertThat(segments.get(0).endMs()).isEqualTo(4500);
        assertThat(segments.get(0).speaker()).isEqualTo("张总");
        assertThat(segments.get(0).text()).isEqualTo("会议开始，请各条线汇报进展。");
        assertThat(segments.get(1).startMs()).isEqualTo(5000);
        assertThat(segments.get(1).speaker()).isEqualTo("李经理");
        assertThat(segments.get(1).text()).isEqualTo("市场方面回款周期拉长。");
    }

    @Test
    void parsesVttWithShortTimestampsAndTags() {
        String vtt = """
                WEBVTT

                00:00.500 --> 00:02.750
                <v 讲师>核心概念讲解</v>

                00:03.000 --> 00:05.000
                重点掌握三个关键步骤。
                """;

        List<VideoSubtitleParser.ParsedSegment> segments = VideoSubtitleParser.parse(vtt, "course.vtt");

        assertThat(segments).hasSize(2);
        assertThat(segments.get(0).startMs()).isEqualTo(500);
        assertThat(segments.get(0).endMs()).isEqualTo(2750);
        assertThat(segments.get(0).text()).isEqualTo("核心概念讲解");
        assertThat(segments.get(1).startMs()).isEqualTo(3000);
        assertThat(segments.get(1).speaker()).isNull();
        assertThat(segments.get(1).text()).isEqualTo("重点掌握三个关键步骤。");
    }

    @Test
    void parsesPlainTextWithSpeakerPrefixAndUntimedStart() {
        String txt = """
                张总：会议决定本周完成整改。请各部门落实。
                李经理: 收到，下周三前提交台账。
                """;

        List<VideoSubtitleParser.ParsedSegment> segments = VideoSubtitleParser.parse(txt, "notes.txt");

        assertThat(segments).hasSize(3);
        assertThat(segments).allSatisfy(s -> assertThat(s.startMs()).isEqualTo(-1));
        assertThat(segments.get(0).speaker()).isEqualTo("张总");
        assertThat(segments.get(0).text()).isEqualTo("会议决定本周完成整改。");
        assertThat(segments.get(1).speaker()).isEqualTo("张总");
        assertThat(segments.get(1).text()).isEqualTo("请各部门落实。");
        assertThat(segments.get(2).speaker()).isEqualTo("李经理");
    }

    @Test
    void emptyOrBlankContentReturnsEmptyList() {
        assertThat(VideoSubtitleParser.parse(null, "a.srt")).isEmpty();
        assertThat(VideoSubtitleParser.parse("  \n ", "a.txt")).isEmpty();
    }

    @Test
    void toMsHandlesHoursAndShortMillis() {
        assertThat(VideoSubtitleParser.toMs("01:", "02", "03", "4")).isEqualTo(3_723_400);
        assertThat(VideoSubtitleParser.toMs(null, "00", "10", "250")).isEqualTo(10_250);
    }
}
