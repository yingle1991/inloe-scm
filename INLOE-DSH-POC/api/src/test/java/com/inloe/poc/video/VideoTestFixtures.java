package com.inloe.poc.video;

import java.time.LocalDateTime;
import java.util.List;

/** 视频模块测试夹具：构造资产、解析结论与知识切片记录，避免各测试重复拼装长构造参数。 */
final class VideoTestFixtures {

    private VideoTestFixtures() {
    }

    static VideoStore.Asset asset(String assetId, String tenantId, String orgId, String classification,
            String ownerId, String status, String title, String category, String tagsJson) {
        LocalDateTime now = LocalDateTime.of(2026, 12, 19, 10, 0);
        return new VideoStore.Asset(assetId, tenantId, "project_001", orgId, title, "描述", category,
                tagsJson, classification, "demo.mp4", "video/mp4", 1024L, 180, 1280, 720, "a".repeat(64),
                tenantId + "/project_001/video/" + assetId + "/source.mp4", null, null, status,
                null, null, "zh", ownerId, "上传人", now, now);
    }

    static VideoStore.Asset asset(String assetId) {
        return asset(assetId, "tenant_001", "org_1", "internal", "usr_owner", "READY", "测试视频", "meeting",
                "[\"会议\",\"风险\"]");
    }

    static VideoStore.Asset asset(String assetId, String title, String category) {
        return asset(assetId, "tenant_001", "org_1", "internal", "usr_owner", "READY", title, category,
                "[\"会议\"]");
    }

    static VideoStore.Analysis analysis(String assetId, String status) {
        LocalDateTime now = LocalDateTime.of(2026, 12, 19, 10, 0);
        return new VideoStore.Analysis(assetId, "tenant_001", "MEETING", "会议摘要", "[]", "[]", "[]",
                "[]", "[]", "[]", "[]", "EXTRACTIVE", null, null, "video-extract/v1", status, 0,
                "CONFIRMED".equals(status) ? "usr_admin" : null,
                "CONFIRMED".equals(status) ? "管理员" : null,
                "CONFIRMED".equals(status) ? now : null, now, now);
    }

    static VideoStore.Chunk chunk(String chunkId, String assetId, int seq, String kind, String title,
            String text, int startMs, int endMs, String speaker, Integer keyframeSeq, Integer keyframeTimeMs) {
        LocalDateTime now = LocalDateTime.of(2026, 12, 19, 10, 0);
        return new VideoStore.Chunk(chunkId, assetId, "tenant_001", "org_1", seq, kind, title, text,
                text.length(), startMs, endMs, speaker, keyframeSeq, keyframeTimeMs, 0, "EXTRACTIVE:rule",
                0, now, now);
    }

    static VideoStore.Chunk chunk(String assetId) {
        return chunk("chk_1", assetId, 0, "CHAPTER", "决议与行动分工",
                "会议决定建立周度风险清单，由各条线负责人每周五中午前更新并及时上报。", 60000, 90000,
                null, 1, 60000);
    }

    static VideoStore.Segment segment(String id, String assetId, int seq, int startMs, int endMs,
            String speaker, String text) {
        return new VideoStore.Segment(id, assetId, "tenant_001", seq, startMs, endMs, speaker, text, "MOCK",
                LocalDateTime.of(2026, 12, 19, 10, 0));
    }

    static VideoStore.Keyframe keyframe(String id, String assetId, int seq, int timeMs, String ocrText,
            String caption, String sceneLabel) {
        return new VideoStore.Keyframe(id, assetId, "tenant_001", seq, timeMs, null, ocrText, caption,
                sceneLabel, "MOCK", LocalDateTime.of(2026, 12, 19, 10, 0));
    }

    static List<VideoStore.Chunk> sampleChunks(String assetId) {
        return List.of(chunk(assetId));
    }
}
