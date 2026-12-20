package com.inloe.poc.video;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * 视频知识模块存取：所有查询按 tenant_id 收口，组织可见范围由服务层用 org_id 过滤。
 * 派生知识（转写/关键帧/结论/切片/同步包）与资产同租户，随资产级联删除。
 */
@Repository
public class VideoStore {

    private final JdbcTemplate jdbc;

    public VideoStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record Asset(String assetId, String tenantId, String projectId, String orgId, String title,
            String description, String category, String tagsJson, String classification, String filename,
            String contentType, long sizeBytes, Integer durationSeconds, Integer width, Integer height,
            String sha256, String storageKey, String subtitleKey, String subtitleFilename, String status,
            String errorCode, String errorMessage, String language, String ownerId, String ownerName,
            LocalDateTime createdAt, LocalDateTime updatedAt) {
    }

    public record Job(String jobId, String assetId, String tenantId, String stage, String status, int progress,
            String message, String errorCode, String errorMessage, LocalDateTime startedAt,
            LocalDateTime finishedAt, LocalDateTime createdAt, LocalDateTime updatedAt) {
    }

    public record Segment(String segmentId, String assetId, String tenantId, int seq, int startMs, int endMs,
            String speaker, String text, String source, LocalDateTime createdAt) {
    }

    public record SegmentDraft(int startMs, int endMs, String speaker, String text, String source) {
    }

    public record Keyframe(String keyframeId, String assetId, String tenantId, int seq, int timeMs,
            String imageKey, String ocrText, String caption, String sceneLabel, String source,
            LocalDateTime createdAt) {
    }

    public record KeyframeDraft(int timeMs, String imageKey, String ocrText, String caption, String sceneLabel,
            String source) {
    }

    public record Analysis(String assetId, String tenantId, String kind, String summary, String topicsJson,
            String chaptersJson, String knowledgePointsJson, String actionsJson, String decisionsJson,
            String keyClipsJson, String quizJson, String generator, String modelProviderId, String model,
            String promptVersion, String status, int manualRevision, String reviewedBy, String reviewedByName,
            LocalDateTime reviewedAt, LocalDateTime createdAt, LocalDateTime updatedAt) {
    }

    public record AnalysisDraft(String kind, String summary, String topicsJson, String chaptersJson,
            String knowledgePointsJson, String actionsJson, String decisionsJson, String keyClipsJson,
            String quizJson, String generator, String modelProviderId, String model, String promptVersion) {
    }

    public record Review(String reviewId, String assetId, String tenantId, String action, String comment,
            String actorId, String actorName, String snapshotJson, LocalDateTime createdAt) {
    }

    public record Chunk(String chunkId, String assetId, String tenantId, String orgId, int seq, String kind,
            String title, String text, int charCount, int startMs, int endMs, String speaker, Integer keyframeSeq,
            Integer keyframeTimeMs, Integer transcriptSeq, String modelVersion, int manualRevision,
            LocalDateTime createdAt, LocalDateTime updatedAt) {
    }

    public record ChunkDraft(String kind, String title, String text, int startMs, int endMs, String speaker,
            Integer keyframeSeq, Integer keyframeTimeMs, Integer transcriptSeq, String modelVersion,
            int manualRevision) {
    }

    public record KbSync(String syncId, String assetId, String tenantId, String mode, String status,
            String format, String knowledgebaseId, String documentId, int chunkCount, String packageKey,
            String packageText, String message, String createdBy, String createdByName, LocalDateTime createdAt) {
    }

    public record KbChunkMap(String sourceChunkId, String qianfanChunkId, String targetKbId,
            String targetDocumentId) {
    }

    // ------------------------------------------------------------------ asset

    public void insertAsset(String assetId, String tenantId, String projectId, String orgId, String title,
            String description, String category, String tagsJson, String classification, String filename,
            String contentType, long sizeBytes, String sha256, String storageKey, String language,
            String ownerId, String ownerName) {
        jdbc.update("""
                INSERT INTO video_asset
                  (asset_id, tenant_id, project_id, org_id, title, description, category, tags_json,
                   classification, filename, content_type, size_bytes, sha256, storage_key, status,
                   language, owner_id, owner_name)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'UPLOADING', ?, ?, ?)
                """, assetId, tenantId, projectId, orgId, title, description, category, tagsJson,
                classification, filename, contentType, sizeBytes, sha256, storageKey, language,
                ownerId, ownerName);
    }

    public Optional<Asset> findAsset(String tenantId, String assetId) {
        return jdbc.query("SELECT * FROM video_asset WHERE tenant_id = ? AND asset_id = ?",
                VideoStore::mapAsset, tenantId, assetId).stream().findFirst();
    }

    public List<Asset> listAssets(String tenantId, String category, String status, String keyword, int limit) {
        StringBuilder sql = new StringBuilder("SELECT * FROM video_asset WHERE tenant_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        if (category != null && !category.isBlank()) {
            sql.append(" AND category = ?");
            args.add(category);
        }
        if (status != null && !status.isBlank()) {
            sql.append(" AND status = ?");
            args.add(status);
        }
        if (keyword != null && !keyword.isBlank()) {
            sql.append(" AND (title LIKE ? OR filename LIKE ? OR IFNULL(tags_json, '') LIKE ?)");
            String like = "%" + keyword.trim() + "%";
            args.add(like);
            args.add(like);
            args.add(like);
        }
        sql.append(" ORDER BY created_at DESC, asset_id DESC LIMIT ?");
        args.add(limit);
        return jdbc.query(sql.toString(), VideoStore::mapAsset, args.toArray());
    }

    public void updateAssetStatus(String tenantId, String assetId, String status, String errorCode,
            String errorMessage) {
        jdbc.update("""
                UPDATE video_asset SET status = ?, error_code = ?, error_message = ?
                WHERE tenant_id = ? AND asset_id = ?
                """, status, errorCode, errorMessage, tenantId, assetId);
    }

    public int updateAssetMeta(String tenantId, String assetId, String title, String description,
            String category, String tagsJson, String classification) {
        return jdbc.update("""
                UPDATE video_asset
                SET title = ?, description = ?, category = ?, tags_json = ?, classification = ?
                WHERE tenant_id = ? AND asset_id = ?
                """, title, description, category, tagsJson, classification, tenantId, assetId);
    }

    public void updateAssetMedia(String tenantId, String assetId, Integer durationSeconds, Integer width,
            Integer height) {
        jdbc.update("""
                UPDATE video_asset SET duration_seconds = ?, width = ?, height = ?
                WHERE tenant_id = ? AND asset_id = ?
                """, durationSeconds, width, height, tenantId, assetId);
    }

    public void updateAssetStorage(String tenantId, String assetId, String storageKey, String contentType) {
        jdbc.update("""
                UPDATE video_asset SET storage_key = ?, content_type = ?
                WHERE tenant_id = ? AND asset_id = ?
                """, storageKey, contentType, tenantId, assetId);
    }

    public void updateAssetSubtitle(String tenantId, String assetId, String subtitleKey, String subtitleFilename) {
        jdbc.update("""
                UPDATE video_asset SET subtitle_key = ?, subtitle_filename = ?
                WHERE tenant_id = ? AND asset_id = ?
                """, subtitleKey, subtitleFilename, tenantId, assetId);
    }

    @Transactional
    public boolean deleteAssetCascade(String tenantId, String assetId) {
        for (String table : List.of("video_transcript_segment", "video_keyframe", "video_knowledge_chunk",
                "video_review", "video_kb_sync", "video_job")) {
            jdbc.update("DELETE FROM " + table + " WHERE tenant_id = ? AND asset_id = ?", tenantId, assetId);
        }
        jdbc.update("DELETE FROM video_analysis WHERE tenant_id = ? AND asset_id = ?", tenantId, assetId);
        return jdbc.update("DELETE FROM video_asset WHERE tenant_id = ? AND asset_id = ?", tenantId, assetId) > 0;
    }

    // -------------------------------------------------------------------- job

    public void insertJob(String jobId, String assetId, String tenantId) {
        jdbc.update("""
                INSERT INTO video_job (job_id, asset_id, tenant_id, stage, status, progress, message)
                VALUES (?, ?, ?, 'INGEST', 'QUEUED', 0, '等待解析')
                """, jobId, assetId, tenantId);
    }

    public void updateJob(String jobId, String stage, String status, int progress, String message) {
        jdbc.update("""
                UPDATE video_job
                SET stage = ?, status = ?, progress = ?, message = ?,
                    started_at = COALESCE(started_at, CURRENT_TIMESTAMP(3))
                WHERE job_id = ?
                """, stage, status, progress, cut(message, 480), jobId);
    }

    public void finishJob(String jobId, String stage, String status, int progress, String message,
            String errorCode, String errorMessage) {
        jdbc.update("""
                UPDATE video_job
                SET stage = ?, status = ?, progress = ?, message = ?, error_code = ?, error_message = ?,
                    finished_at = CURRENT_TIMESTAMP(3)
                WHERE job_id = ?
                """, stage, status, progress, cut(message, 480), errorCode, cut(errorMessage, 480), jobId);
    }

    public Optional<Job> latestJob(String tenantId, String assetId) {
        return jdbc.query("""
                SELECT * FROM video_job WHERE tenant_id = ? AND asset_id = ?
                ORDER BY created_at DESC, job_id DESC LIMIT 1
                """, VideoStore::mapJob, tenantId, assetId).stream().findFirst();
    }

    public Optional<Job> findJob(String jobId) {
        return jdbc.query("SELECT * FROM video_job WHERE job_id = ?", VideoStore::mapJob, jobId)
                .stream().findFirst();
    }

    /** 启动恢复：未完成的作业（QUEUED/RUNNING）按创建时间重新入队。 */
    public List<Job> listRecoverableJobs(int limit) {
        return jdbc.query("""
                SELECT * FROM video_job WHERE status IN ('QUEUED', 'RUNNING')
                ORDER BY created_at ASC, job_id ASC LIMIT ?
                """, VideoStore::mapJob, limit);
    }

    // --------------------------------------------------------------- segments

    @Transactional
    public void replaceSegments(String tenantId, String assetId, List<SegmentDraft> drafts) {
        jdbc.update("DELETE FROM video_transcript_segment WHERE tenant_id = ? AND asset_id = ?", tenantId, assetId);
        int seq = 0;
        for (SegmentDraft draft : drafts) {
            jdbc.update("""
                    INSERT INTO video_transcript_segment
                      (segment_id, asset_id, tenant_id, seq, start_ms, end_ms, speaker, text, source)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, newId(), assetId, tenantId, seq++, draft.startMs(), draft.endMs(),
                    draft.speaker(), draft.text(), draft.source());
        }
    }

    public List<Segment> listSegments(String tenantId, String assetId) {
        return jdbc.query("""
                SELECT * FROM video_transcript_segment WHERE tenant_id = ? AND asset_id = ?
                ORDER BY seq ASC, start_ms ASC
                """, VideoStore::mapSegment, tenantId, assetId);
    }

    // --------------------------------------------------------------- keyframes

    @Transactional
    public void replaceKeyframes(String tenantId, String assetId, List<KeyframeDraft> drafts) {
        jdbc.update("DELETE FROM video_keyframe WHERE tenant_id = ? AND asset_id = ?", tenantId, assetId);
        int seq = 0;
        for (KeyframeDraft draft : drafts) {
            jdbc.update("""
                    INSERT INTO video_keyframe
                      (keyframe_id, asset_id, tenant_id, seq, time_ms, image_key, ocr_text, caption,
                       scene_label, source)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, newId(), assetId, tenantId, seq++, draft.timeMs(), draft.imageKey(),
                    draft.ocrText(), draft.caption(), draft.sceneLabel(), draft.source());
        }
    }

    public List<Keyframe> listKeyframes(String tenantId, String assetId) {
        return jdbc.query("""
                SELECT * FROM video_keyframe WHERE tenant_id = ? AND asset_id = ?
                ORDER BY seq ASC, time_ms ASC
                """, VideoStore::mapKeyframe, tenantId, assetId);
    }

    // ---------------------------------------------------------------- analysis

    public void saveAnalysis(String tenantId, String assetId, AnalysisDraft draft, boolean resetReview) {
        if (resetReview) {
            jdbc.update("""
                    INSERT INTO video_analysis
                      (asset_id, tenant_id, kind, summary, topics_json, chapters_json, knowledge_points_json,
                       actions_json, decisions_json, key_clips_json, quiz_json, generator, model_provider_id,
                       model, prompt_version, status, manual_revision)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'DRAFT', 0)
                    ON DUPLICATE KEY UPDATE
                      kind = VALUES(kind), summary = VALUES(summary), topics_json = VALUES(topics_json),
                      chapters_json = VALUES(chapters_json), knowledge_points_json = VALUES(knowledge_points_json),
                      actions_json = VALUES(actions_json), decisions_json = VALUES(decisions_json),
                      key_clips_json = VALUES(key_clips_json), quiz_json = VALUES(quiz_json),
                      generator = VALUES(generator), model_provider_id = VALUES(model_provider_id),
                      model = VALUES(model), prompt_version = VALUES(prompt_version),
                      status = 'DRAFT', manual_revision = 0, reviewed_by = NULL, reviewed_by_name = NULL,
                      reviewed_at = NULL
                    """, assetId, tenantId, draft.kind(), draft.summary(), draft.topicsJson(),
                    draft.chaptersJson(), draft.knowledgePointsJson(), draft.actionsJson(),
                    draft.decisionsJson(), draft.keyClipsJson(), draft.quizJson(), draft.generator(),
                    draft.modelProviderId(), draft.model(), draft.promptVersion());
        } else {
            jdbc.update("""
                    INSERT INTO video_analysis
                      (asset_id, tenant_id, kind, summary, topics_json, chapters_json, knowledge_points_json,
                       actions_json, decisions_json, key_clips_json, quiz_json, generator, model_provider_id,
                       model, prompt_version, status, manual_revision)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'DRAFT', 0)
                    ON DUPLICATE KEY UPDATE
                      kind = VALUES(kind), summary = VALUES(summary), topics_json = VALUES(topics_json),
                      chapters_json = VALUES(chapters_json), knowledge_points_json = VALUES(knowledge_points_json),
                      actions_json = VALUES(actions_json), decisions_json = VALUES(decisions_json),
                      key_clips_json = VALUES(key_clips_json), quiz_json = VALUES(quiz_json),
                      generator = VALUES(generator), model_provider_id = VALUES(model_provider_id),
                      model = VALUES(model)
                    """, assetId, tenantId, draft.kind(), draft.summary(), draft.topicsJson(),
                    draft.chaptersJson(), draft.knowledgePointsJson(), draft.actionsJson(),
                    draft.decisionsJson(), draft.keyClipsJson(), draft.quizJson(), draft.generator(),
                    draft.modelProviderId(), draft.model(), draft.promptVersion());
        }
    }

    public Optional<Analysis> findAnalysis(String tenantId, String assetId) {
        return jdbc.query("SELECT * FROM video_analysis WHERE tenant_id = ? AND asset_id = ?",
                VideoStore::mapAnalysis, tenantId, assetId).stream().findFirst();
    }

    /** 人工修订：覆盖结论内容并回到 DRAFT 状态，manual_revision 自增，清空复核人。 */
    public int updateAnalysisDraft(String tenantId, String assetId, String kind, String summary,
            String topicsJson, String chaptersJson, String knowledgePointsJson, String actionsJson,
            String decisionsJson, String keyClipsJson, String quizJson) {
        return jdbc.update("""
                UPDATE video_analysis
                SET kind = ?, summary = ?, topics_json = ?, chapters_json = ?, knowledge_points_json = ?,
                    actions_json = ?, decisions_json = ?, key_clips_json = ?, quiz_json = ?,
                    status = 'DRAFT', manual_revision = manual_revision + 1,
                    reviewed_by = NULL, reviewed_by_name = NULL, reviewed_at = NULL
                WHERE tenant_id = ? AND asset_id = ?
                """, kind, summary, topicsJson, chaptersJson, knowledgePointsJson, actionsJson,
                decisionsJson, keyClipsJson, quizJson, tenantId, assetId);
    }

    /** 人工确认结论：仅 DRAFT 可确认，条件更新防并发重复确认。 */
    public int confirmAnalysis(String tenantId, String assetId, String actorId, String actorName) {
        return jdbc.update("""
                UPDATE video_analysis
                SET status = 'CONFIRMED', reviewed_by = ?, reviewed_by_name = ?,
                    reviewed_at = CURRENT_TIMESTAMP(3)
                WHERE tenant_id = ? AND asset_id = ? AND status = 'DRAFT'
                """, actorId, actorName, tenantId, assetId);
    }

    public void insertReview(String tenantId, String assetId, String action, String comment,
            String actorId, String actorName, String snapshotJson) {
        jdbc.update("""
                INSERT INTO video_review
                  (review_id, asset_id, tenant_id, action, comment, actor_id, actor_name, snapshot_json)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, newId(), assetId, tenantId, action, cut(comment, 480), actorId, actorName, snapshotJson);
    }

    public List<Review> listReviews(String tenantId, String assetId, int limit) {
        return jdbc.query("""
                SELECT * FROM video_review WHERE tenant_id = ? AND asset_id = ?
                ORDER BY created_at DESC, review_id DESC LIMIT ?
                """, VideoStore::mapReview, tenantId, assetId, limit);
    }

    // ------------------------------------------------------------------ chunks

    @Transactional
    public void replaceChunks(String tenantId, String assetId, String orgId, List<ChunkDraft> drafts) {
        jdbc.update("DELETE FROM video_knowledge_chunk WHERE tenant_id = ? AND asset_id = ?", tenantId, assetId);
        int seq = 0;
        for (ChunkDraft draft : drafts) {
            jdbc.update("""
                    INSERT INTO video_knowledge_chunk
                      (chunk_id, asset_id, tenant_id, org_id, seq, kind, title, text, char_count,
                       start_ms, end_ms, speaker, keyframe_seq, keyframe_time_ms, transcript_seq,
                       model_version, manual_revision)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, newId(), assetId, tenantId, orgId, seq++, draft.kind(), draft.title(),
                    draft.text(), draft.text() == null ? 0 : draft.text().length(), draft.startMs(),
                    draft.endMs(), draft.speaker(), draft.keyframeSeq(), draft.keyframeTimeMs(),
                    draft.transcriptSeq(), draft.modelVersion(), draft.manualRevision());
        }
    }

    public List<Chunk> listChunks(String tenantId, String assetId) {
        return jdbc.query("""
                SELECT * FROM video_knowledge_chunk WHERE tenant_id = ? AND asset_id = ?
                ORDER BY seq ASC, start_ms ASC
                """, VideoStore::mapChunk, tenantId, assetId);
    }

    public List<Chunk> listChunksForAssets(String tenantId, List<String> assetIds) {
        if (assetIds == null || assetIds.isEmpty()) {
            return List.of();
        }
        String placeholders = String.join(",", Collections.nCopies(assetIds.size(), "?"));
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        args.addAll(assetIds);
        return jdbc.query("SELECT * FROM video_knowledge_chunk WHERE tenant_id = ? AND asset_id IN ("
                + placeholders + ") ORDER BY asset_id ASC, seq ASC", VideoStore::mapChunk, args.toArray());
    }

    // ----------------------------------------------------------------- kb sync

    public void insertKbSync(String syncId, String assetId, String tenantId, String mode, String status,
            String knowledgebaseId, String documentId, int chunkCount, String packageKey, String packageText,
            String message, String createdBy, String createdByName) {
        jdbc.update("""
                INSERT INTO video_kb_sync
                  (sync_id, asset_id, tenant_id, mode, status, format, knowledgebase_id, document_id,
                   chunk_count, package_key, package_text, message, created_by, created_by_name)
                VALUES (?, ?, ?, ?, ?, 'JSONL', ?, ?, ?, ?, ?, ?, ?, ?)
                """, syncId, assetId, tenantId, mode, status, knowledgebaseId, documentId, chunkCount,
                packageKey, packageText, cut(message, 480), createdBy, createdByName);
    }

    public List<KbSync> listKbSyncs(String tenantId, String assetId, int limit) {
        return jdbc.query("""
                SELECT * FROM video_kb_sync WHERE tenant_id = ? AND asset_id = ?
                ORDER BY created_at DESC, sync_id DESC LIMIT ?
                """, VideoStore::mapKbSync, tenantId, assetId, limit);
    }

    public Optional<KbSync> findKbSync(String tenantId, String assetId, String syncId) {
        return jdbc.query("""
                SELECT * FROM video_kb_sync WHERE tenant_id = ? AND asset_id = ? AND sync_id = ?
                """, VideoStore::mapKbSync, tenantId, assetId, syncId).stream().findFirst();
    }

    public List<KbChunkMap> listKbChunkMaps(String tenantId, String assetId, String knowledgebaseId,
            String documentId) {
        return jdbc.query("""
                SELECT source_chunk_id, qianfan_chunk_id, target_kb_id, target_document_id
                FROM video_kb_chunk_map
                WHERE tenant_id = ? AND asset_id = ? AND target_kb_id = ? AND target_document_id = ?
                ORDER BY map_id ASC
                """, (rs, rowNum) -> new KbChunkMap(
                        rs.getString("source_chunk_id"), rs.getString("qianfan_chunk_id"),
                        rs.getString("target_kb_id"), rs.getString("target_document_id")),
                tenantId, assetId, knowledgebaseId, documentId);
    }

    public void insertKbChunkMap(String syncId, String tenantId, String assetId, String knowledgebaseId,
            String documentId, String sourceChunkId, String qianfanChunkId) {
        jdbc.update("""
                INSERT INTO video_kb_chunk_map
                  (tenant_id, asset_id, sync_id, source_chunk_id, target_kb_id, target_document_id,
                   qianfan_chunk_id)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, tenantId, assetId, syncId, sourceChunkId, knowledgebaseId, documentId,
                qianfanChunkId);
    }

    public void deleteKbChunkMap(String tenantId, String assetId, String qianfanChunkId) {
        jdbc.update("""
                DELETE FROM video_kb_chunk_map
                WHERE tenant_id = ? AND asset_id = ? AND qianfan_chunk_id = ?
                """, tenantId, assetId, qianfanChunkId);
    }

    // ------------------------------------------------------------------ mappers

    private static Asset mapAsset(ResultSet rs, int rowNum) throws SQLException {
        return new Asset(
                rs.getString("asset_id"), rs.getString("tenant_id"), rs.getString("project_id"),
                rs.getString("org_id"), rs.getString("title"), rs.getString("description"),
                rs.getString("category"), rs.getString("tags_json"), rs.getString("classification"),
                rs.getString("filename"), rs.getString("content_type"), rs.getLong("size_bytes"),
                (Integer) rs.getObject("duration_seconds"), (Integer) rs.getObject("width"),
                (Integer) rs.getObject("height"), rs.getString("sha256"), rs.getString("storage_key"),
                rs.getString("subtitle_key"), rs.getString("subtitle_filename"), rs.getString("status"),
                rs.getString("error_code"), rs.getString("error_message"), rs.getString("language"),
                rs.getString("owner_id"), rs.getString("owner_name"),
                ts(rs.getTimestamp("created_at")), ts(rs.getTimestamp("updated_at")));
    }

    private static Job mapJob(ResultSet rs, int rowNum) throws SQLException {
        return new Job(
                rs.getString("job_id"), rs.getString("asset_id"), rs.getString("tenant_id"),
                rs.getString("stage"), rs.getString("status"), rs.getInt("progress"),
                rs.getString("message"), rs.getString("error_code"), rs.getString("error_message"),
                ts(rs.getTimestamp("started_at")), ts(rs.getTimestamp("finished_at")),
                ts(rs.getTimestamp("created_at")), ts(rs.getTimestamp("updated_at")));
    }

    private static Segment mapSegment(ResultSet rs, int rowNum) throws SQLException {
        return new Segment(
                rs.getString("segment_id"), rs.getString("asset_id"), rs.getString("tenant_id"),
                rs.getInt("seq"), rs.getInt("start_ms"), rs.getInt("end_ms"), rs.getString("speaker"),
                rs.getString("text"), rs.getString("source"), ts(rs.getTimestamp("created_at")));
    }

    private static Keyframe mapKeyframe(ResultSet rs, int rowNum) throws SQLException {
        return new Keyframe(
                rs.getString("keyframe_id"), rs.getString("asset_id"), rs.getString("tenant_id"),
                rs.getInt("seq"), rs.getInt("time_ms"), rs.getString("image_key"), rs.getString("ocr_text"),
                rs.getString("caption"), rs.getString("scene_label"), rs.getString("source"),
                ts(rs.getTimestamp("created_at")));
    }

    private static Analysis mapAnalysis(ResultSet rs, int rowNum) throws SQLException {
        return new Analysis(
                rs.getString("asset_id"), rs.getString("tenant_id"), rs.getString("kind"),
                rs.getString("summary"), rs.getString("topics_json"), rs.getString("chapters_json"),
                rs.getString("knowledge_points_json"), rs.getString("actions_json"),
                rs.getString("decisions_json"), rs.getString("key_clips_json"), rs.getString("quiz_json"),
                rs.getString("generator"), rs.getString("model_provider_id"), rs.getString("model"),
                rs.getString("prompt_version"), rs.getString("status"), rs.getInt("manual_revision"),
                rs.getString("reviewed_by"), rs.getString("reviewed_by_name"),
                ts(rs.getTimestamp("reviewed_at")), ts(rs.getTimestamp("created_at")),
                ts(rs.getTimestamp("updated_at")));
    }

    private static Review mapReview(ResultSet rs, int rowNum) throws SQLException {
        return new Review(
                rs.getString("review_id"), rs.getString("asset_id"), rs.getString("tenant_id"),
                rs.getString("action"), rs.getString("comment"), rs.getString("actor_id"),
                rs.getString("actor_name"), rs.getString("snapshot_json"), ts(rs.getTimestamp("created_at")));
    }

    private static Chunk mapChunk(ResultSet rs, int rowNum) throws SQLException {
        return new Chunk(
                rs.getString("chunk_id"), rs.getString("asset_id"), rs.getString("tenant_id"),
                rs.getString("org_id"), rs.getInt("seq"), rs.getString("kind"), rs.getString("title"),
                rs.getString("text"), rs.getInt("char_count"), rs.getInt("start_ms"), rs.getInt("end_ms"),
                rs.getString("speaker"), (Integer) rs.getObject("keyframe_seq"),
                (Integer) rs.getObject("keyframe_time_ms"), (Integer) rs.getObject("transcript_seq"),
                rs.getString("model_version"), rs.getInt("manual_revision"),
                ts(rs.getTimestamp("created_at")), ts(rs.getTimestamp("updated_at")));
    }

    private static KbSync mapKbSync(ResultSet rs, int rowNum) throws SQLException {
        return new KbSync(
                rs.getString("sync_id"), rs.getString("asset_id"), rs.getString("tenant_id"),
                rs.getString("mode"), rs.getString("status"), rs.getString("format"),
                rs.getString("knowledgebase_id"), rs.getString("document_id"), rs.getInt("chunk_count"),
                rs.getString("package_key"), rs.getString("package_text"), rs.getString("message"),
                rs.getString("created_by"), rs.getString("created_by_name"), ts(rs.getTimestamp("created_at")));
    }

    static LocalDateTime ts(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toLocalDateTime();
    }

    static String cut(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() > max ? value.substring(0, max) : value;
    }

    static String newId() {
        return java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 24);
    }
}
