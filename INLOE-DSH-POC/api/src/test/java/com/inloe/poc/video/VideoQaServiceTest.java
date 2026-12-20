package com.inloe.poc.video;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.inloe.poc.knowledge.QianfanKnowledgeDtos.KnowledgeChunk;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.QueryResponse;
import com.inloe.poc.knowledge.QianfanKnowledgeProperties;
import com.inloe.poc.knowledge.QianfanKnowledgeService;
import com.inloe.poc.persistence.TaskPersistence;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class VideoQaServiceTest {

    private final VideoStore store = mock(VideoStore.class);
    private final VideoRetriever retriever = new VideoRetriever();
    private final VideoModelClient modelClient = mock(VideoModelClient.class);
    private final QianfanKnowledgeService qianfanService = mock(QianfanKnowledgeService.class);
    private final TaskPersistence persistence = mock(TaskPersistence.class);
    private final VideoProperties props = VideoProperties.defaults();
    private final QianfanKnowledgeProperties qianfanConfigured = new QianfanKnowledgeProperties(
            "http://qf.example:9000", "ak", "sk", "proj-default", "rerank-v1", List.of("kb-default"), 5);
    private final QianfanKnowledgeProperties qianfanMissing = new QianfanKnowledgeProperties(
            "", "", "", "", "", List.of(), 5);
    private final VideoStore.Asset asset = VideoTestFixtures.asset("vid_1");

    @BeforeEach
    void setUp() {
        when(store.listChunks("tenant_001", "vid_1")).thenReturn(List.of(VideoTestFixtures.chunk("vid_1")));
        when(store.listSegments("tenant_001", "vid_1")).thenReturn(List.of());
        when(store.listKeyframes("tenant_001", "vid_1")).thenReturn(List.of());
        when(modelClient.complete(any(), any(), any()))
                .thenThrow(new IllegalStateException("平台未配置默认模型服务商"));
    }

    @Test
    void extractiveFallbackWhenQianfanMissingAndLlmUnavailable() {
        VideoQaService service = service(qianfanMissing);

        Map<String, Object> result = service.ask("tenant_001", "usr_1", "HUMAN", asset,
                "周度风险清单", 6, null, null);

        assertThat(result).containsEntry("assetId", "vid_1")
                .containsEntry("generator", "EXTRACTIVE")
                .containsEntry("model", null)
                .containsEntry("query", "周度风险清单");
        assertThat(String.valueOf(result.get("answer"))).contains("[01:00]").contains("决议与行动分工");
        @SuppressWarnings("unchecked")
        Map<String, Object> qianfan = (Map<String, Object>) result.get("qianfan");
        assertThat(qianfan).containsEntry("status", "NOT_CONFIGURED").containsEntry("error", null);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> citations = (List<Map<String, Object>>) result.get("citations");
        assertThat(citations).hasSize(1);
        assertThat(citations.get(0)).containsEntry("kind", "chunk")
                .containsEntry("startMs", 60000)
                .containsEntry("startTime", "01:00")
                .containsEntry("keyframeSeq", 1)
                .containsEntry("keyframeTimeMs", 60000);
        verify(persistence).recordAudit(eq("tenant_001"), eq("usr_1"), eq("HUMAN"), eq("VIDEO_QA"),
                eq("vid_1"), anyMap());
        verifyNoInteractions(qianfanService);
    }

    @Test
    void fusesQianfanChunksWhenConfigured() {
        when(qianfanService.queryForTool(eq("tenant_001"), eq("video-qa:vid_1"), any()))
                .thenReturn(new QueryResponse("proj-default", "hybrid", List.of("kb_1"), "rerank-v1", 1,
                        List.of(new KnowledgeChunk("c1", "kb_1", "doc_1", "风险管理制度.pdf", "paragraph",
                                "各单位每周五报送风险清单。", 8.0, 0.91, 1, Map.of(), Map.of(), List.of(),
                                "2026-12-19T00:00:00Z", "2026-12-19T00:00:00Z"))));
        VideoQaService service = service(qianfanConfigured);

        Map<String, Object> result = service.ask("tenant_001", "usr_1", "HUMAN", asset,
                "风险清单", 6, null, List.of("kb_1"));

        @SuppressWarnings("unchecked")
        Map<String, Object> qianfan = (Map<String, Object>) result.get("qianfan");
        assertThat(qianfan).containsEntry("status", "OK");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> chunks = (List<Map<String, Object>>) qianfan.get("chunks");
        assertThat(chunks).hasSize(1);
        assertThat(chunks.get(0)).containsEntry("kind", "qianfan").containsEntry("title", "风险管理制度.pdf");
        assertThat(String.valueOf(result.get("answer"))).contains("千帆知识库").contains("风险管理制度.pdf");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> citations = (List<Map<String, Object>>) result.get("citations");
        assertThat(citations).anyMatch(c -> "qianfan".equals(c.get("kind")));
    }

    @Test
    void qianfanDegradesWhenCallFailsOrSkippedByRequest() {
        when(qianfanService.queryForTool(any(), any(), any())).thenThrow(new RuntimeException("timeout"));
        VideoQaService configured = service(qianfanConfigured);

        Map<String, Object> degraded = configured.ask("tenant_001", "usr_1", "HUMAN", asset,
                "风险清单", 6, null, null);
        @SuppressWarnings("unchecked")
        Map<String, Object> qianfan = (Map<String, Object>) degraded.get("qianfan");
        assertThat(qianfan).containsEntry("status", "DEGRADED").containsEntry("error", "timeout");

        Map<String, Object> skipped = configured.ask("tenant_001", "usr_1", "HUMAN", asset,
                "风险清单", 6, false, null);
        @SuppressWarnings("unchecked")
        Map<String, Object> qianfanSkipped = (Map<String, Object>) skipped.get("qianfan");
        assertThat(qianfanSkipped).containsEntry("status", "SKIPPED");
    }

    @Test
    void usesLlmAnswerWhenProviderAvailable() {
        org.mockito.Mockito.doReturn(new VideoModelClient.Result("根据视频 [01:00]，会议决定建立周度风险清单。",
                        "prov-1", "qwen-max"))
                .when(modelClient).complete(any(), any(), any());
        VideoQaService service = service(qianfanMissing);

        Map<String, Object> result = service.ask("tenant_001", "usr_1", "HUMAN", asset,
                "风险清单", 3, null, null);

        assertThat(result).containsEntry("generator", "LLM")
                .containsEntry("model", "qwen-max")
                .containsEntry("providerId", "prov-1");
        assertThat(String.valueOf(result.get("answer"))).contains("[01:00]");
    }

    @Test
    void noEvidenceReturnsExplicitNotFoundAnswer() {
        when(store.listChunks("tenant_001", "vid_1")).thenReturn(List.of());
        VideoQaService service = service(qianfanMissing);

        Map<String, Object> result = service.ask("tenant_001", "usr_1", "HUMAN", asset,
                "完全无关的问题", 6, null, null);

        assertThat(String.valueOf(result.get("answer"))).contains("未在视频");
        assertThat(result).containsEntry("generator", "EXTRACTIVE");
        verify(modelClient, never()).complete(any(), any(), any());
    }

    @Test
    void rejectsBlankOrOverlongQuestion() {
        VideoQaService service = service(qianfanMissing);

        assertThatThrownBy(() -> service.ask("tenant_001", "usr_1", "HUMAN", asset, "  ", null, null, null))
                .isInstanceOfSatisfying(VideoException.class, e -> {
                    assertThat(e.status()).isEqualTo(400);
                    assertThat(e.code()).isEqualTo(VideoException.QA_INVALID);
                });
        assertThatThrownBy(() -> service.ask("tenant_001", "usr_1", "HUMAN", asset, "问".repeat(1025),
                null, null, null))
                .isInstanceOfSatisfying(VideoException.class,
                        e -> assertThat(e.code()).isEqualTo(VideoException.QA_INVALID));
    }

    @Test
    void crossVideoSearchAttachesAssetMetadata() {
        when(store.listChunksForAssets("tenant_001", List.of("vid_1"))).thenReturn(VideoTestFixtures.sampleChunks("vid_1"));
        when(store.listSegments("tenant_001", "vid_1")).thenReturn(List.of());
        when(store.listKeyframes("tenant_001", "vid_1")).thenReturn(List.of());
        VideoQaService service = service(qianfanMissing);

        Map<String, Object> result = service.search(List.of(asset), "风险清单", 5);

        assertThat(result).containsEntry("total", 1).containsEntry("query", "风险清单");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> matches = (List<Map<String, Object>>) result.get("matches");
        assertThat(matches.get(0)).containsEntry("assetId", "vid_1")
                .containsEntry("assetTitle", "测试视频")
                .containsEntry("assetCategory", "meeting")
                .containsEntry("startMs", 60000)
                .containsEntry("startTime", "01:00");
        assertThat(service.search(List.of(asset), "  ", 5)).containsEntry("total", 0);
    }

    private VideoQaService service(QianfanKnowledgeProperties qianfanProps) {
        return new VideoQaService(store, retriever, modelClient, props, qianfanService, qianfanProps,
                persistence);
    }
}
