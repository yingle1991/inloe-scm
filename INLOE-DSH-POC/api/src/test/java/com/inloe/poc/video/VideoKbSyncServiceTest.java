package com.inloe.poc.video;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.inloe.poc.knowledge.QianfanKnowledgeClient;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.CreatedChunk;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.DocumentListResponse;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.DocumentView;
import com.inloe.poc.persistence.TaskPersistence;
import com.inloe.poc.storage.ObjectStorageService;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;

class VideoKbSyncServiceTest {

    private final VideoStore store = mock(VideoStore.class);
    private final TaskPersistence persistence = mock(TaskPersistence.class);
    private final QianfanKnowledgeClient qianfanClient = mock(QianfanKnowledgeClient.class);
    private final VideoProperties props = VideoProperties.defaults();
    private final ObjectMapper mapper = new ObjectMapper();
    private final Object[] inserted = new Object[1];
    private final VideoKbSyncService service;

    @SuppressWarnings("unchecked")
    VideoKbSyncServiceTest() {
        ObjectProvider<ObjectStorageService> storageProvider = mock(ObjectProvider.class);
        when(storageProvider.getIfAvailable()).thenReturn(null);
        service = new VideoKbSyncService(store, props, storageProvider, persistence, qianfanClient);
    }

    private final VideoStore.Asset asset = VideoTestFixtures.asset("vid_1");

    @BeforeEach
    void setUp() {
        when(store.listChunks("tenant_001", "vid_1")).thenReturn(VideoTestFixtures.sampleChunks("vid_1"));
        when(qianfanClient.configured()).thenReturn(true);
        when(store.listKbChunkMaps(any(), any(), any(), any())).thenReturn(List.of());
        doAnswer(inv -> {
            inserted[0] = inv.getArguments();
            return null;
        }).when(store).insertKbSync(any(), any(), any(), any(), any(), any(), any(), anyInt(), any(), any(),
                any(), any(), any());
        when(store.findKbSync(eq("tenant_001"), eq("vid_1"), anyString())).thenAnswer(inv -> {
            Object[] a = (Object[]) inserted[0];
            if (a == null) {
                return Optional.empty();
            }
            return Optional.of(new VideoStore.KbSync((String) a[0], "vid_1", "tenant_001", (String) a[3],
                    (String) a[4], VideoKbSyncService.FORMAT_VERSION, (String) a[5], (String) a[6],
                    (Integer) a[7], (String) a[8], (String) a[9], (String) a[10], (String) a[11],
                    (String) a[12], LocalDateTime.now()));
        });
    }

    @Test
    void buildPackageProducesSelfDescribingJsonlLines() throws Exception {
        String jsonl = service.buildPackage(asset, VideoTestFixtures.analysis("vid_1", "CONFIRMED"),
                VideoTestFixtures.sampleChunks("vid_1"));

        String[] lines = jsonl.strip().split("\n");
        assertThat(lines).hasSize(1);
        Map<?, ?> line = mapper.readValue(lines[0], Map.class);
        @SuppressWarnings("unchecked")
        Map<String, Object> typed = (Map<String, Object>) line;
        assertThat(typed).containsEntry("formatVersion", "video-kb/v1")
                .containsEntry("source", "inloe-video")
                .containsEntry("assetId", "vid_1")
                .containsEntry("videoId", "vid_1")
                .containsEntry("tenantId", "tenant_001")
                .containsEntry("title", "决议与行动分工")
                .containsEntry("chunkKind", "CHAPTER")
                .containsEntry("startMs", 60000)
                .containsEntry("endMs", 90000)
                .containsEntry("startTime", "01:00")
                .containsEntry("endTime", "01:30")
                .containsEntry("keyframeSeq", 1)
                .containsEntry("keyframeTimeMs", 60000)
                .containsEntry("transcriptSeq", 0)
                .containsEntry("modelVersion", "EXTRACTIVE:rule")
                .containsEntry("manualRevision", 0)
                .containsEntry("analysisKind", "MEETING")
                .containsEntry("analysisStatus", "CONFIRMED")
                .containsEntry("tags", List.of("会议", "风险"));
    }

    @Test
    void createExportPackagesConfirmedAnalysisAndAudits() {
        when(store.findAnalysis("tenant_001", "vid_1"))
                .thenReturn(Optional.of(VideoTestFixtures.analysis("vid_1", "CONFIRMED")));

        Map<String, Object> result = service.create(asset, null, null, null, " 人工复核完成 ", "usr_admin",
                "管理员", "HUMAN");

        String syncId = String.valueOf(result.get("syncId"));
        assertThat(syncId).startsWith("vkb_");
        assertThat(result).containsEntry("assetId", "vid_1")
                .containsEntry("mode", "EXPORT")
                .containsEntry("status", "PACKAGED")
                .containsEntry("format", "video-kb/v1")
                .containsEntry("chunkCount", 1)
                .containsEntry("downloadUrl", "/api/videos/vid_1/kb-sync/" + syncId);
        assertThat(String.valueOf(result.get("message"))).contains("已生成 JSONL 同步包").contains("备注：人工复核完成");

        ArgumentCaptor<String> packageText = ArgumentCaptor.forClass(String.class);
        verify(store).insertKbSync(eq(syncId), eq("vid_1"), eq("tenant_001"), eq("EXPORT"), eq("PACKAGED"),
                eq(null), eq(null), eq(1), eq(null), packageText.capture(), anyString(), eq("usr_admin"),
                eq("管理员"));
        assertThat(packageText.getValue().strip().split("\n")).hasSize(1);
        verify(persistence).recordAudit(eq("tenant_001"), eq("usr_admin"), eq("HUMAN"), eq("VIDEO_KB_SYNC"),
                eq("vid_1"), anyMap());
    }

    @Test
    void createRegisterRequiresKnowledgebaseAndDocumentId() {
        when(store.findAnalysis("tenant_001", "vid_1"))
                .thenReturn(Optional.of(VideoTestFixtures.analysis("vid_1", "CONFIRMED")));

        assertThatThrownBy(() -> service.create(asset, "REGISTER", "kb_1", null, null, "usr_admin",
                "管理员", "HUMAN"))
                .isInstanceOfSatisfying(VideoException.class, e -> {
                    assertThat(e.status()).isEqualTo(400);
                    assertThat(e.code()).isEqualTo(VideoException.KB_REGISTER_INVALID);
                });

        Map<String, Object> registered = service.create(asset, "register", "kb_1", "doc_9", null,
                "usr_admin", "管理员", "HUMAN");
        assertThat(registered).containsEntry("mode", "REGISTER")
                .containsEntry("status", "REGISTERED")
                .containsEntry("knowledgebaseId", "kb_1")
                .containsEntry("documentId", "doc_9");
        assertThat(String.valueOf(registered.get("message"))).contains("未调用平台写入接口");
    }

    @Test
    void createPushFailsWith503WhenEndpointMissing() {
        when(store.findAnalysis("tenant_001", "vid_1"))
                .thenReturn(Optional.of(VideoTestFixtures.analysis("vid_1", "CONFIRMED")));

        assertThatThrownBy(() -> service.create(asset, "PUSH", "kb_1", "doc_1", null, "usr_admin",
                "管理员", "HUMAN"))
                .isInstanceOfSatisfying(VideoException.class, e -> {
                    assertThat(e.status()).isEqualTo(503);
                    assertThat(e.code()).isEqualTo(VideoException.KB_PUSH_UNCONFIGURED);
                });
    }

    @Test
    void createRequiresConfirmedAnalysisAndValidMode() {
        when(store.findAnalysis("tenant_001", "vid_1"))
                .thenReturn(Optional.of(VideoTestFixtures.analysis("vid_1", "DRAFT")));

        assertThatThrownBy(() -> service.create(asset, "EXPORT", null, null, null, "usr_admin", "管理员",
                "HUMAN"))
                .isInstanceOfSatisfying(VideoException.class, e -> {
                    assertThat(e.status()).isEqualTo(409);
                    assertThat(e.code()).isEqualTo(VideoException.ANALYSIS_REQUIRED);
                });

        when(store.findAnalysis("tenant_001", "vid_1"))
                .thenReturn(Optional.of(VideoTestFixtures.analysis("vid_1", "CONFIRMED")));
        assertThatThrownBy(() -> service.create(asset, "DROP", null, null, null, "usr_admin", "管理员",
                "HUMAN"))
                .isInstanceOfSatisfying(VideoException.class, e -> {
                    assertThat(e.status()).isEqualTo(400);
                    assertThat(e.code()).isEqualTo(VideoException.UPLOAD_INVALID);
                });
    }

    @Test
    void createFailsWhenAnalysisMissingOrChunksEmpty() {
        when(store.findAnalysis("tenant_001", "vid_1")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.create(asset, "EXPORT", null, null, null, "usr_admin", "管理员",
                "HUMAN"))
                .isInstanceOfSatisfying(VideoException.class,
                        e -> assertThat(e.code()).isEqualTo(VideoException.ANALYSIS_REQUIRED));

        when(store.findAnalysis("tenant_001", "vid_1"))
                .thenReturn(Optional.of(VideoTestFixtures.analysis("vid_1", "CONFIRMED")));
        when(store.listChunks("tenant_001", "vid_1")).thenReturn(List.of());
        assertThatThrownBy(() -> service.create(asset, "EXPORT", null, null, null, "usr_admin", "管理员",
                "HUMAN"))
                .isInstanceOfSatisfying(VideoException.class, e -> {
                    assertThat(e.status()).isEqualTo(409);
                    assertThat(e.code()).isEqualTo(VideoException.STATE_CONFLICT);
                });
    }

    @Test
    void autoAfterConfirmSwallowsFailure() {
        when(store.findAnalysis("tenant_001", "vid_1")).thenReturn(Optional.empty());

        assertThat(service.autoAfterConfirm(asset, "usr_admin", "管理员")).isNull();
    }

    @Test
    void createQianfanWritesChunksIntoUniqueDocument() {
        when(store.findAnalysis("tenant_001", "vid_1"))
                .thenReturn(Optional.of(VideoTestFixtures.analysis("vid_1", "CONFIRMED")));
        when(qianfanClient.describeDocuments("kb_video", 1, 100)).thenReturn(new DocumentListResponse(
                "kb_video", 1, List.of(new DocumentView("doc_video", "video-kb.md", "md", "completed"))));
        when(qianfanClient.createChunk(eq("kb_video"), eq("doc_video"), anyString()))
                .thenReturn(new CreatedChunk("qf_chunk_1", "req-1"));

        Map<String, Object> result = service.create(asset, "QIANFAN", " kb_video ", null, " 写入测试 ",
                "usr_admin", "管理员", "HUMAN");

        String syncId = String.valueOf(result.get("syncId"));
        assertThat(result).containsEntry("mode", "QIANFAN")
                .containsEntry("status", "SYNCED")
                .containsEntry("knowledgebaseId", "kb_video")
                .containsEntry("documentId", "doc_video")
                .containsEntry("chunkCount", 1)
                .containsEntry("downloadUrl", "/api/videos/vid_1/kb-sync/" + syncId);
        assertThat(String.valueOf(result.get("message")))
                .contains("已直接写入千帆知识库（1 条切片，承载文档：doc_video）")
                .contains("备注：写入测试");

        ArgumentCaptor<String> content = ArgumentCaptor.forClass(String.class);
        verify(qianfanClient).createChunk(eq("kb_video"), eq("doc_video"), content.capture());
        assertThat(content.getValue())
                .contains("【INLOE 视频知识】测试视频")
                .contains("视频ID：vid_1")
                .contains("切片ID：chk_1")
                .contains("时间段：01:00-01:30")
                .contains("切片标题：决议与行动分工")
                .contains("会议决定建立周度风险清单");
        verify(store).insertKbChunkMap(syncId, "tenant_001", "vid_1", "kb_video", "doc_video",
                "chk_1", "qf_chunk_1");
        verify(store).insertKbSync(eq(syncId), eq("vid_1"), eq("tenant_001"), eq("QIANFAN"), eq("SYNCED"),
                eq("kb_video"), eq("doc_video"), eq(1), eq(null), anyString(), anyString(), eq("usr_admin"),
                eq("管理员"));
    }

    @Test
    void createQianfanRequiresPlaceholderDocumentWhenKnowledgeBaseEmpty() {
        when(store.findAnalysis("tenant_001", "vid_1"))
                .thenReturn(Optional.of(VideoTestFixtures.analysis("vid_1", "CONFIRMED")));
        when(qianfanClient.describeDocuments("kb_empty", 1, 100)).thenReturn(new DocumentListResponse(
                "kb_empty", 0, List.of()));

        assertThatThrownBy(() -> service.create(asset, "QIANFAN", "kb_empty", null, null, "usr_admin",
                "管理员", "HUMAN"))
                .isInstanceOfSatisfying(VideoException.class, e -> {
                    assertThat(e.status()).isEqualTo(409);
                    assertThat(e.code()).isEqualTo(VideoException.KB_QIANFAN_DOCUMENT_REQUIRED);
                    assertThat(e.getMessage()).contains("暂无文档").contains("占位文档");
                });
        verify(qianfanClient, never()).createChunk(anyString(), anyString(), anyString());
        verify(store, never()).insertKbSync(any(), any(), any(), any(), any(), any(), any(), anyInt(), any(),
                any(), any(), any(), any());
    }

    @Test
    void createQianfanRequiresDocumentIdWhenKnowledgeBaseHasMultipleDocuments() {
        when(store.findAnalysis("tenant_001", "vid_1"))
                .thenReturn(Optional.of(VideoTestFixtures.analysis("vid_1", "CONFIRMED")));
        when(qianfanClient.describeDocuments("kb_multi", 1, 100)).thenReturn(new DocumentListResponse(
                "kb_multi", 2, List.of(
                        new DocumentView("doc_a", "a.md", "md", "completed"),
                        new DocumentView("doc_b", "b.md", "md", "completed"))));
        when(qianfanClient.createChunk(eq("kb_multi"), eq("doc_b"), anyString()))
                .thenReturn(new CreatedChunk("qf_chunk_2", "req-2"));

        assertThatThrownBy(() -> service.create(asset, "QIANFAN", "kb_multi", null, null, "usr_admin",
                "管理员", "HUMAN"))
                .isInstanceOfSatisfying(VideoException.class, e -> {
                    assertThat(e.status()).isEqualTo(409);
                    assertThat(e.code()).isEqualTo(VideoException.KB_QIANFAN_DOCUMENT_REQUIRED);
                    assertThat(e.getMessage()).contains("多个文档").contains("doc_a").contains("doc_b");
                });

        Map<String, Object> result = service.create(asset, "QIANFAN", "kb_multi", "doc_b", null,
                "usr_admin", "管理员", "HUMAN");
        assertThat(result).containsEntry("status", "SYNCED").containsEntry("documentId", "doc_b");
        verify(qianfanClient).createChunk(eq("kb_multi"), eq("doc_b"), anyString());
    }

    @Test
    void createQianfanRejectsDocumentOutsideTargetKnowledgeBase() {
        when(store.findAnalysis("tenant_001", "vid_1"))
                .thenReturn(Optional.of(VideoTestFixtures.analysis("vid_1", "CONFIRMED")));
        when(qianfanClient.describeDocuments("kb_video", 1, 100)).thenReturn(new DocumentListResponse(
                "kb_video", 1, List.of(new DocumentView("doc_video", "video-kb.md", "md", "completed"))));

        assertThatThrownBy(() -> service.create(asset, "QIANFAN", "kb_video", "doc_other", null, "usr_admin",
                "管理员", "HUMAN"))
                .isInstanceOfSatisfying(VideoException.class, e -> {
                    assertThat(e.status()).isEqualTo(400);
                    assertThat(e.code()).isEqualTo(VideoException.KB_QIANFAN_DOCUMENT_INVALID);
                });
        verify(qianfanClient, never()).createChunk(anyString(), anyString(), anyString());
    }

    @Test
    void createQianfanResyncDeletesPreviousMappedChunksFirst() {
        when(store.findAnalysis("tenant_001", "vid_1"))
                .thenReturn(Optional.of(VideoTestFixtures.analysis("vid_1", "CONFIRMED")));
        when(qianfanClient.describeDocuments("kb_video", 1, 100)).thenReturn(new DocumentListResponse(
                "kb_video", 1, List.of(new DocumentView("doc_video", "video-kb.md", "md", "completed"))));
        when(store.listKbChunkMaps("tenant_001", "vid_1", "kb_video", "doc_video"))
                .thenReturn(List.of(new VideoStore.KbChunkMap("chk_1", "qf_old", "kb_video", "doc_video")));
        when(qianfanClient.createChunk(eq("kb_video"), eq("doc_video"), anyString()))
                .thenReturn(new CreatedChunk("qf_new", "req-3"));

        Map<String, Object> result = service.create(asset, "QIANFAN", "kb_video", "doc_video", null,
                "usr_admin", "管理员", "HUMAN");

        assertThat(result).containsEntry("status", "SYNCED");
        verify(qianfanClient).deleteChunk("kb_video", "qf_old");
        verify(store).deleteKbChunkMap("tenant_001", "vid_1", "qf_old");
        verify(store).insertKbChunkMap(anyString(), eq("tenant_001"), eq("vid_1"), eq("kb_video"),
                eq("doc_video"), eq("chk_1"), eq("qf_new"));
    }

    @Test
    void createQianfanRollsBackCreatedChunksWhenLaterChunkFails() {
        when(store.findAnalysis("tenant_001", "vid_1"))
                .thenReturn(Optional.of(VideoTestFixtures.analysis("vid_1", "CONFIRMED")));
        VideoStore.Chunk second = VideoTestFixtures.chunk("chk_2", "vid_1", 1, "TIME", "第二个切片",
                "第二段内容", 90000, 120000, "王经理", null, null);
        when(store.listChunks("tenant_001", "vid_1"))
                .thenReturn(List.of(VideoTestFixtures.chunk("vid_1"), second));
        when(qianfanClient.describeDocuments("kb_video", 1, 100)).thenReturn(new DocumentListResponse(
                "kb_video", 1, List.of(new DocumentView("doc_video", "video-kb.md", "md", "completed"))));
        when(qianfanClient.createChunk(eq("kb_video"), eq("doc_video"), contains("切片ID：chk_1")))
                .thenReturn(new CreatedChunk("qf_1", "req-4"));
        when(qianfanClient.createChunk(eq("kb_video"), eq("doc_video"), contains("切片ID：chk_2")))
                .thenThrow(new IllegalStateException("上游失败"));

        assertThatThrownBy(() -> service.create(asset, "QIANFAN", "kb_video", "doc_video", null,
                "usr_admin", "管理员", "HUMAN"))
                .isInstanceOfSatisfying(VideoException.class, e -> {
                    assertThat(e.status()).isEqualTo(502);
                    assertThat(e.code()).isEqualTo(VideoException.KB_QIANFAN_SYNC_FAILED);
                    assertThat(e.getMessage()).contains("上游失败");
                });

        verify(qianfanClient).deleteChunk("kb_video", "qf_1");
        verify(store).deleteKbChunkMap("tenant_001", "vid_1", "qf_1");
        verify(store).insertKbSync(anyString(), eq("vid_1"), eq("tenant_001"), eq("QIANFAN"), eq("FAILED"),
                eq("kb_video"), eq("doc_video"), eq(2), any(), any(), anyString(), eq("usr_admin"),
                eq("管理员"));
    }

    @Test
    void createQianfanUnconfiguredFailsWith503() {
        when(store.findAnalysis("tenant_001", "vid_1"))
                .thenReturn(Optional.of(VideoTestFixtures.analysis("vid_1", "CONFIRMED")));
        when(qianfanClient.configured()).thenReturn(false);

        assertThatThrownBy(() -> service.create(asset, "QIANFAN", "kb_video", null, null, "usr_admin",
                "管理员", "HUMAN"))
                .isInstanceOfSatisfying(VideoException.class, e -> {
                    assertThat(e.status()).isEqualTo(503);
                    assertThat(e.code()).isEqualTo(VideoException.KB_QIANFAN_UNCONFIGURED);
                });
    }
}
