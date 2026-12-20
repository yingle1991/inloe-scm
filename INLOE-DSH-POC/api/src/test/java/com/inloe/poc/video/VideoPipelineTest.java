package com.inloe.poc.video;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class VideoPipelineTest {

    @Test
    void extensionOfNormalizesCaseAndHandlesMissingExtension() {
        assertThat(VideoPipeline.extensionOf("a/b/Meeting.Final.MP4")).isEqualTo("mp4");
        assertThat(VideoPipeline.extensionOf("noext")).isEmpty();
        assertThat(VideoPipeline.extensionOf("trailing.")).isEmpty();
        assertThat(VideoPipeline.extensionOf(null)).isEmpty();
    }

    @Test
    void promptsDescribeRequiredFieldsAndIncludeTranscriptAndKeyframes() {
        assertThat(VideoPipeline.analyzeSystemPrompt())
                .contains("MEETING|TRAINING|GENERAL", "decisions", "actions", "quiz", "startMs");
        VideoStore.Asset asset = VideoTestFixtures.asset("vid_1", "年度经营分析会", "meeting");
        List<VideoStore.SegmentDraft> segments = List.of(
                new VideoStore.SegmentDraft(0, 5000, "张总", "会议决定建立周度风险清单。", "MOCK"));
        List<VideoStore.KeyframeDraft> frames = List.of(
                new VideoStore.KeyframeDraft(3000, null, "PPT · 风险清单", "画面展示风险清单", "决议", "MOCK"));

        String prompt = VideoPipeline.analyzeUserPrompt(asset, segments, frames, 180);

        assertThat(prompt).contains("视频标题：年度经营分析会")
                .contains("[00:00 - 00:05] 张总：会议决定建立周度风险清单。")
                .contains("[00:03] 决议｜PPT · 风险清单｜画面展示风险清单")
                .contains("请输出 JSON 对象。");
    }

    @Test
    void fromLlmNormalizesStructuredOutputAndMarksLlmGenerator() {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("kind", "meeting");
        root.put("summary", "本次会议明确了风险清单机制。");
        root.put("chapters", List.of(
                Map.of("title", "开场", "summary", "开场摘要", "startMs", 0, "endMs", 30000),
                Map.of("title", "决议", "summary", "决议摘要", "startMs", 30000, "endMs", 60000)));
        root.put("actions", List.of(
                Map.of("item", "梳理回款台账", "owner", "李经理", "dueDate", "下周三前", "startMs", 1000,
                        "endMs", 4000)));
        root.put("decisions", List.of(Map.of("decision", "建立周度风险清单", "startMs", 2000)));
        root.put("quiz", List.of(
                Map.of("question", "Q1", "options", List.of("A. 对", "B. 错", "C. 其他", "D. 以上"),
                        "answer", "a", "explanation", "原文指出", "startMs", 3000),
                Map.of("question", "无效题", "options", List.of("只有一个选项"))));

        VideoStore.AnalysisDraft draft = VideoPipeline.fromLlm(root,
                VideoTestFixtures.asset("vid_1", "年度经营分析会", "meeting"),
                new VideoModelClient.Result("raw", "prov-1", "qwen-max"));

        assertThat(draft.kind()).isEqualTo("MEETING");
        assertThat(draft.generator()).isEqualTo("LLM");
        assertThat(draft.modelProviderId()).isEqualTo("prov-1");
        assertThat(draft.model()).isEqualTo("qwen-max");
        assertThat(draft.promptVersion()).isEqualTo(VideoPipeline.PROMPT_VERSION);
        assertThat(draft.summary()).contains("风险清单机制");
        assertThat(VideoJson.list(draft.chaptersJson())).hasSize(2);
        assertThat(VideoJson.list(draft.topicsJson())).hasSize(2);
        List<Map<String, Object>> actions = VideoJson.list(draft.actionsJson());
        assertThat(actions).hasSize(1);
        assertThat(actions.get(0)).containsEntry("owner", "李经理").containsEntry("dueDate", "下周三前");
        assertThat(VideoJson.list(draft.decisionsJson()).get(0)).containsEntry("decision", "建立周度风险清单");
        List<Map<String, Object>> quiz = VideoJson.list(draft.quizJson());
        assertThat(quiz).hasSize(1);
        assertThat(quiz.get(0)).containsEntry("answer", "A");
    }

    @Test
    void fromLlmDerivesTopicsFromChaptersAndKindFromCategory() {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("chapters", List.of(Map.of("title", "核心概念", "summary", "概念摘要", "startMs", 0)));
        root.put("kind", "UNKNOWN");

        VideoStore.AnalysisDraft draft = VideoPipeline.fromLlm(root,
                VideoTestFixtures.asset("vid_2", "流程培训", "training"),
                new VideoModelClient.Result("raw", "prov-1", "qwen-max"));

        assertThat(draft.kind()).isEqualTo("TRAINING");
        assertThat(VideoJson.list(draft.topicsJson())).hasSize(1);
        assertThat(VideoJson.list(draft.chaptersJson()).get(0)).containsEntry("endMs", 30000);
    }

    @Test
    void fromLlmRejectsEmptyStructuredOutput() {
        assertThatThrownBy(() -> VideoPipeline.fromLlm(Map.of("summary", " "),
                VideoTestFixtures.asset("vid_1"), new VideoModelClient.Result("raw", "p", "m")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("summary/chapters/topics");
    }
}
