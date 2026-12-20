package com.inloe.poc.video;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class VideoExtractiveAnalyzerTest {

    private final VideoExtractiveAnalyzer analyzer = new VideoExtractiveAnalyzer();

    @Test
    void meetingExtractsDecisionsAndActionItemsWithOwnerAndDueDate() {
        List<VideoStore.SegmentDraft> segments = VideoMockLibrary.segments("年度经营分析会", "meeting", 180);
        List<VideoStore.KeyframeDraft> frames = VideoMockLibrary.keyframes("年度经营分析会", "meeting", 180,
                segments, 30, 20);

        VideoStore.AnalysisDraft draft = analyzer.analyze("年度经营分析会", "meeting", segments, frames, 180);

        assertThat(draft.kind()).isEqualTo("MEETING");
        assertThat(draft.generator()).isEqualTo("EXTRACTIVE");
        assertThat(draft.promptVersion()).isEqualTo(VideoExtractiveAnalyzer.PROMPT_VERSION);
        assertThat(draft.summary()).contains("年度经营分析会");
        assertThat(VideoJson.list(draft.chaptersJson())).isNotEmpty();
        List<Map<String, Object>> decisions = VideoJson.list(draft.decisionsJson());
        assertThat(decisions).isNotEmpty();
        assertThat(decisions.get(0).get("decision").toString()).contains("建立周度风险清单");
        List<Map<String, Object>> actions = VideoJson.list(draft.actionsJson());
        assertThat(actions).isNotEmpty();
        assertThat(actions).anySatisfy(a -> {
            assertThat(a.get("owner")).isNotNull();
            assertThat(a.get("dueDate")).isNotNull();
            assertThat(a.get("startMs")).isInstanceOf(Integer.class);
        });
        assertThat(VideoJson.list(draft.quizJson())).isEmpty();
    }

    @Test
    void trainingExtractsKnowledgePointsAndQuiz() {
        List<VideoStore.SegmentDraft> segments = VideoMockLibrary.segments("新员工流程培训", "training", 180);

        VideoStore.AnalysisDraft draft = analyzer.analyze("新员工流程培训", "training", segments, List.of(),
                180);

        assertThat(draft.kind()).isEqualTo("TRAINING");
        assertThat(VideoJson.list(draft.knowledgePointsJson())).isNotEmpty();
        List<Map<String, Object>> quiz = VideoJson.list(draft.quizJson());
        assertThat(quiz).isNotEmpty();
        assertThat(quiz.get(0).get("question")).asString().contains("下列说法正确的是");
        assertThat((List<?>) quiz.get(0).get("options")).hasSizeGreaterThanOrEqualTo(2);
        assertThat(quiz.get(0).get("answer")).isEqualTo("A");
    }

    @Test
    void handlesNoSegmentsByFallingBackToDurationChapters() {
        VideoStore.AnalysisDraft draft = analyzer.analyze("空视频", "presentation", List.of(), List.of(), 90);

        assertThat(draft.kind()).isEqualTo("GENERAL");
        assertThat(VideoJson.list(draft.chaptersJson())).isNotEmpty();
    }

    @Test
    void ownerAndDueDateRules() {
        assertThat(VideoExtractiveAnalyzer.extractOwner("行动项：李经理负责梳理回款台账。")).isEqualTo("李经理");
        assertThat(VideoExtractiveAnalyzer.extractOwner("该项工作由王工牵头推进")).isEqualTo("王工");
        assertThat(VideoExtractiveAnalyzer.extractOwner("由各条线负责人落实")).isNull();
        assertThat(VideoExtractiveAnalyzer.extractDueDate("于下周三前提交")).isEqualTo("下周三前");
        assertThat(VideoExtractiveAnalyzer.extractDueDate("请于6月30日前完成")).isEqualTo("6月30日前");
        assertThat(VideoExtractiveAnalyzer.extractDueDate("尽快完成")).isNull();
    }
}
