package com.inloe.poc.video;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.inloe.poc.bid.tools.BidToolContext;
import com.inloe.poc.org.OrgRepository;
import com.inloe.poc.org.OrgScopeService;
import com.inloe.poc.persistence.TaskPersistence;
import com.inloe.poc.storage.ObjectStorageClient;
import com.inloe.poc.storage.ObjectStorageService;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.access.AccessDeniedException;

class VideoServiceTest {

    private final VideoStore store = mock(VideoStore.class);
    private final VideoPipeline pipeline = mock(VideoPipeline.class);
    private final VideoKbSyncService kbSync = mock(VideoKbSyncService.class);
    private final VideoQaService qaService = mock(VideoQaService.class);
    private final OrgScopeService orgScope = mock(OrgScopeService.class);
    private final OrgRepository orgRepository = mock(OrgRepository.class);
    private final TaskPersistence persistence = mock(TaskPersistence.class);
    private final ObjectStorageService storage = mock(ObjectStorageService.class);
    private final VideoProperties props = VideoProperties.defaults();
    private final VideoService service;

    @SuppressWarnings("unchecked")
    VideoServiceTest() {
        ObjectProvider<ObjectStorageService> storageProvider = mock(ObjectProvider.class);
        when(storageProvider.getIfAvailable()).thenReturn(storage);
        service = new VideoService(store, props, pipeline, kbSync, qaService, new VideoChunker(), orgScope,
                orgRepository, persistence, storageProvider);
    }

    @BeforeEach
    void setUp() {
        when(store.latestJob(anyString(), anyString())).thenReturn(Optional.empty());
        when(storage.presignPut(anyString(), anyString(), anyString(), anyString()))
                .thenReturn(new ObjectStorageClient.PresignedUrl("http://minio.local/upload",
                        Instant.parse("2026-12-19T12:00:00Z")));
        when(storage.presignGet(anyString(), anyString(), anyString()))
                .thenReturn(new ObjectStorageClient.PresignedUrl("http://minio.local/play",
                        Instant.parse("2026-12-19T12:00:00Z")));
    }

    @Test
    void viewerForToolContextUsesTenantScopeWhenOrgMissing() {
        VideoService.Viewer viewer = service.viewerFor(
                new BidToolContext("tenant_001", "project_001", "task_001", "viewer"));

        assertThat(viewer.tenantId()).isEqualTo("tenant_001");
        assertThat(viewer.projectId()).isEqualTo("project_001");
        assertThat(viewer.actorType()).isEqualTo("AGENT");
        assertThat(viewer.role()).isEqualTo("ANALYST");
        assertThat(viewer.userId()).isEqualTo("tool:task_001");
        assertThat(viewer.allOrg()).isTrue();
        assertThat(viewer.orgIds()).isEmpty();
        verifyNoInteractions(orgRepository);
    }

    @Test
    void viewerForToolContextWithOrgResolvesSubtree() {
        when(orgRepository.subtreeIds("tenant_001", "org_1")).thenReturn(List.of("org_1", "org_11"));

        VideoService.Viewer viewer = service.viewerFor(
                new BidToolContext("tenant_001", "org_1", "project_002", "task_002", "viewer"));

        assertThat(viewer.allOrg()).isFalse();
        assertThat(viewer.orgIds()).containsExactlyInAnyOrder("org_1", "org_11");
        assertThat(viewer.projectId()).isEqualTo("project_002");
    }

    @Test
    void supplierIsDeniedFromVideoModule() {
        VideoService.Viewer supplier = viewer("SUPPLIER", "usr_supplier", "org_1", true, Set.of());

        assertThatThrownBy(() -> service.list(supplier, null, null, null, null))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.search(supplier, "风险", null, 5))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void listInheritsVisibilityByOrgClassificationAndOwnership() {
        VideoStore.Asset publicAsset = VideoTestFixtures.asset("vid_public", "tenant_001", "org_1", "internal",
                "usr_owner", "READY", "公开视频", "meeting", "[]");
        VideoStore.Asset restricted = VideoTestFixtures.asset("vid_restricted", "tenant_001", "org_1",
                "restricted", "usr_owner", "READY", "受限视频", "meeting", "[]");
        VideoStore.Asset otherOrg = VideoTestFixtures.asset("vid_other_org", "tenant_001", "org_2", "internal",
                "usr_owner", "READY", "其他组织视频", "meeting", "[]");
        when(store.listAssets("tenant_001", null, null, null, 50))
                .thenReturn(List.of(publicAsset, restricted, otherOrg));

        VideoService.Viewer submitter = viewer("SUBMITTER", "usr_1", "org_1", false, Set.of("org_1"));
        assertThat(assetIds(service.list(submitter, null, null, null, null))).containsExactly("vid_public");

        VideoService.Viewer owner = viewer("SUBMITTER", "usr_owner", "org_1", false, Set.of("org_1"));
        assertThat(assetIds(service.list(owner, null, null, null, null)))
                .containsExactly("vid_public", "vid_restricted");

        VideoService.Viewer analyst = viewer("ANALYST", "usr_analyst", "org_1", false, Set.of("org_1"));
        assertThat(assetIds(service.list(analyst, null, null, null, null)))
                .containsExactly("vid_public", "vid_restricted");

        VideoService.Viewer admin = viewer("ADMIN", "usr_admin", "org_1", true, Set.of());
        assertThat(assetIds(service.list(admin, null, null, null, null)))
                .containsExactly("vid_public", "vid_restricted", "vid_other_org");
    }

    @Test
    void presignUploadValidatesTypeSizeAndClassification() {
        VideoService.Viewer submitter = viewer("SUBMITTER", "usr_1", "org_1", false, Set.of("org_1"));
        String sha = "a".repeat(64);

        assertThatThrownBy(() -> service.presignUpload(submitter,
                new VideoDtos.UploadRequest("demo.exe", null, 1024L, sha, null, null, "meeting", null, null,
                        null, null)))
                .isInstanceOfSatisfying(VideoException.class, e -> {
                    assertThat(e.status()).isEqualTo(415);
                    assertThat(e.code()).isEqualTo(VideoException.TYPE_UNSUPPORTED);
                });
        assertThatThrownBy(() -> service.presignUpload(submitter,
                new VideoDtos.UploadRequest("demo.mp4", null, props.maxVideoBytes() + 1, sha, null, null,
                        "meeting", null, null, null, null)))
                .isInstanceOfSatisfying(VideoException.class, e -> {
                    assertThat(e.status()).isEqualTo(413);
                    assertThat(e.code()).isEqualTo(VideoException.TOO_LARGE);
                });
        assertThatThrownBy(() -> service.presignUpload(submitter,
                new VideoDtos.UploadRequest("demo.mp4", null, 1024L, sha, null, null, "meeting", null,
                        "restricted", null, null)))
                .isInstanceOf(AccessDeniedException.class);

        VideoService.Viewer admin = viewer("ADMIN", "usr_admin", "org_1", true, Set.of());
        var presign = service.presignUpload(admin,
                new VideoDtos.UploadRequest("会议录像.MP4", null, 1024L, sha, null, null, "meeting",
                        List.of(" 经营 ", "经营", ""), "internal", null, null));

        assertThat(String.valueOf(presign.get("assetId"))).startsWith("vid_");
        assertThat(presign).containsEntry("method", "PUT")
                .containsEntry("uploadUrl", "http://minio.local/upload")
                .containsEntry("status", "UPLOADING")
                .containsEntry("headers", java.util.Map.of("Content-Type", "video/mp4"));
        verify(store).insertAsset(eq(String.valueOf(presign.get("assetId"))), eq("tenant_001"), eq("project_001"),
                eq("org_1"), eq("会议录像"), org.mockito.ArgumentMatchers.isNull(), eq("meeting"), eq("[\"经营\"]"), eq("internal"),
                eq("会议录像.MP4"), eq("video/mp4"), eq(1024L), eq(sha), anyString(), eq("zh"), eq("usr_admin"),
                anyString());
    }

    @Test
    void completeUploadIsIdempotentWhenAlreadyProcessed() {
        VideoStore.Asset ready = VideoTestFixtures.asset("vid_1");
        when(store.findAsset("tenant_001", "vid_1")).thenReturn(Optional.of(ready));
        VideoService.Viewer admin = viewer("ADMIN", "usr_admin", "org_1", true, Set.of());

        var result = service.completeUpload(admin, "vid_1");

        assertThat(result).containsEntry("assetId", "vid_1").containsEntry("status", "READY");
        verifyNoInteractions(storage, pipeline);
    }

    @Test
    void confirmAnalysisRequiresReviewerAndRejectsDuplicateConfirm() {
        VideoStore.Asset ready = VideoTestFixtures.asset("vid_1");
        when(store.findAsset("tenant_001", "vid_1")).thenReturn(Optional.of(ready));

        VideoService.Viewer submitter = viewer("SUBMITTER", "usr_1", "org_1", false, Set.of("org_1"));
        assertThatThrownBy(() -> service.confirmAnalysis(submitter, "vid_1", null))
                .isInstanceOf(AccessDeniedException.class);

        VideoService.Viewer analyst = viewer("ANALYST", "usr_analyst", "org_1", false, Set.of("org_1"));
        when(store.findAnalysis("tenant_001", "vid_1"))
                .thenReturn(Optional.of(VideoTestFixtures.analysis("vid_1", "DRAFT")));
        when(store.confirmAnalysis("tenant_001", "vid_1", "usr_analyst", "分析员")).thenReturn(0);
        assertThatThrownBy(() -> service.confirmAnalysis(analyst, "vid_1", null))
                .isInstanceOfSatisfying(VideoException.class, e -> {
                    assertThat(e.status()).isEqualTo(409);
                    assertThat(e.code()).isEqualTo(VideoException.ANALYSIS_CONFIRMED);
                });

        when(store.confirmAnalysis("tenant_001", "vid_1", "usr_analyst", "分析员")).thenReturn(1);
        when(store.findAnalysis("tenant_001", "vid_1"))
                .thenReturn(Optional.of(VideoTestFixtures.analysis("vid_1", "CONFIRMED")));
        when(kbSync.autoAfterConfirm(eq(ready), eq("usr_analyst"), eq("分析员")))
                .thenReturn(java.util.Map.of("syncId", "vkb_1", "status", "PACKAGED"));

        var result = service.confirmAnalysis(analyst, "vid_1", new VideoDtos.ConfirmRequest("同意"));

        assertThat(result).containsEntry("status", "CONFIRMED").containsKey("kbSync");
        verify(store).insertReview(eq("tenant_001"), eq("vid_1"), eq("CONFIRM"), eq("同意"), eq("usr_analyst"),
                eq("分析员"), anyString());
        verify(persistence).recordAudit(eq("tenant_001"), eq("usr_analyst"), eq("HUMAN"), eq("VIDEO_ANALYSIS_CONFIRM"),
                eq("vid_1"), any());
    }

    @Test
    void saveAnalysisRejectsNonReadyAndRebuildsChunksForReviewer() {
        VideoStore.Asset ready = VideoTestFixtures.asset("vid_1");
        when(store.findAsset("tenant_001", "vid_1")).thenReturn(Optional.of(ready));
        VideoService.Viewer submitter = viewer("SUBMITTER", "usr_1", "org_1", false, Set.of("org_1"));
        assertThatThrownBy(() -> service.saveAnalysis(submitter, "vid_1", new VideoDtos.AnalysisSaveRequest(
                null, "摘要", null, null, null, null, null, null, null, null)))
                .isInstanceOf(AccessDeniedException.class);

        VideoService.Viewer approver = viewer("APPROVER", "usr_approver", "org_1", false, Set.of("org_1"));
        when(store.findAnalysis("tenant_001", "vid_1"))
                .thenReturn(Optional.of(VideoTestFixtures.analysis("vid_1", "DRAFT")));
        when(store.listSegments("tenant_001", "vid_1")).thenReturn(List.of());
        when(store.listKeyframes("tenant_001", "vid_1")).thenReturn(List.of());
        when(store.updateAnalysisDraft(eq("tenant_001"), eq("vid_1"), eq("MEETING"), eq("修订后的摘要"),
                anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(1);

        var result = service.saveAnalysis(approver, "vid_1", new VideoDtos.AnalysisSaveRequest(
                null, "修订后的摘要", null, null, null, null, null, null, null, "人工校正"));

        assertThat(result).containsKey("manualRevision").containsEntry("status", "DRAFT");
        verify(store).replaceChunks(eq("tenant_001"), eq("vid_1"), eq("org_1"), anyList());
        verify(store).insertReview(eq("tenant_001"), eq("vid_1"), eq("SAVE"), eq("人工校正"), eq("usr_approver"),
                eq("待审核"), anyString());
    }

    @Test
    void detailReturnsPermissionCapabilitiesAndPlayback() {
        when(store.findAsset("tenant_001", "vid_1")).thenReturn(Optional.of(VideoTestFixtures.asset("vid_1")));
        when(store.findAnalysis("tenant_001", "vid_1")).thenReturn(Optional.empty());
        when(store.listSegments("tenant_001", "vid_1")).thenReturn(List.of());
        when(store.listKeyframes("tenant_001", "vid_1")).thenReturn(List.of());
        when(store.listChunks("tenant_001", "vid_1")).thenReturn(List.of());
        when(store.listReviews("tenant_001", "vid_1", 20)).thenReturn(List.of());
        when(store.listKbSyncs("tenant_001", "vid_1", 20)).thenReturn(List.of());

        VideoService.Viewer submitter = viewer("SUBMITTER", "usr_1", "org_1", false, Set.of("org_1"));
        @SuppressWarnings("unchecked")
        java.util.Map<String, Object> caps = (java.util.Map<String, Object>) service.detail(submitter, "vid_1")
                .get("capabilities");
        assertThat(caps).containsEntry("canEdit", false)
                .containsEntry("canDelete", false)
                .containsEntry("canReview", false)
                .containsEntry("canKbSync", false)
                .containsEntry("canQa", true);

        VideoService.Viewer admin = viewer("ADMIN", "usr_admin", "org_1", true, Set.of());
        var detail = service.detail(admin, "vid_1");
        @SuppressWarnings("unchecked")
        java.util.Map<String, Object> adminCaps = (java.util.Map<String, Object>) detail.get("capabilities");
        assertThat(adminCaps).containsEntry("canEdit", true)
                .containsEntry("canDelete", true)
                .containsEntry("canReview", true)
                .containsEntry("canKbSync", true);
        @SuppressWarnings("unchecked")
        java.util.Map<String, Object> playback = (java.util.Map<String, Object>) detail.get("playback");
        assertThat(playback).containsEntry("url", "http://minio.local/play");
    }

    private static List<Object> assetIds(java.util.Map<String, Object> listResult) {
        @SuppressWarnings("unchecked")
        List<java.util.Map<String, Object>> items = (List<java.util.Map<String, Object>>) listResult.get("items");
        return items.stream().map(i -> i.get("assetId")).toList();
    }

    private static VideoService.Viewer viewer(String role, String userId, String orgId, boolean allOrg,
            Set<String> orgIds) {
        return new VideoService.Viewer("tenant_001", "project_001", orgId, userId, userId,
                switch (role) {
                    case "ADMIN" -> "管理员";
                    case "ANALYST" -> "分析员";
                    case "APPROVER" -> "待审核";
                    default -> "提交人";
                }, role, "HUMAN", allOrg, orgIds);
    }
}
