package com.inloe.poc.video;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.bid.tools.BidToolContext;
import com.inloe.poc.org.OrgRepository;
import com.inloe.poc.org.OrgScope;
import com.inloe.poc.org.OrgScopeService;
import com.inloe.poc.persistence.TaskPersistence;
import com.inloe.poc.storage.ObjectStorageClient;
import com.inloe.poc.storage.ObjectStorageException;
import com.inloe.poc.storage.ObjectStorageService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

/**
 * 视频资产业务编排：权限继承（租户/组织/密级/角色）、预签名直传与完成校验、解析重跑、字幕旁路、
 * 人工复核（修订与确认）、知识库同步与检索问答入口。所有查询按 tenant_id 收口，越权统一按不存在处理。
 */
@Service
public class VideoService {

    private static final Logger log = LoggerFactory.getLogger(VideoService.class);
    private static final String DEFAULT_PROJECT = "project_001";
    private static final long MAX_SUBTITLE_BYTES = 2L * 1024 * 1024;
    private static final Set<String> PROCESSING_STATES = Set.of("QUEUED", "PROCESSING");
    private static final Map<String, String> VIDEO_TYPES = Map.ofEntries(
            Map.entry("mp4", "video/mp4"),
            Map.entry("m4v", "video/mp4"),
            Map.entry("mov", "video/quicktime"),
            Map.entry("mkv", "video/x-matroska"),
            Map.entry("webm", "video/webm"),
            Map.entry("avi", "video/x-msvideo"),
            Map.entry("flv", "video/x-flv"),
            Map.entry("wmv", "video/x-ms-wmv"),
            Map.entry("mpeg", "video/mpeg"),
            Map.entry("mpg", "video/mpeg"),
            Map.entry("ts", "video/mp2t"),
            Map.entry("3gp", "video/3gpp"));

    public record Viewer(String tenantId, String projectId, String orgId, String userId, String username,
            String displayName, String role, String actorType, boolean allOrg, Set<String> orgIds) {

        public boolean admin() {
            return "ADMIN".equals(role);
        }

        public boolean analyst() {
            return "ANALYST".equals(role);
        }

        public boolean approver() {
            return "APPROVER".equals(role);
        }

        public boolean submitter() {
            return "SUBMITTER".equals(role);
        }

        public boolean supplier() {
            return "SUPPLIER".equals(role);
        }

        public boolean reviewer() {
            return admin() || analyst() || approver();
        }

        public boolean uploader() {
            return admin() || analyst() || submitter();
        }
    }

    private final VideoStore store;
    private final VideoProperties props;
    private final VideoPipeline pipeline;
    private final VideoKbSyncService kbSync;
    private final VideoQaService qaService;
    private final VideoChunker chunker;
    private final OrgScopeService orgScope;
    private final OrgRepository orgRepository;
    private final TaskPersistence persistence;
    private final ObjectProvider<ObjectStorageService> storageProvider;

    public VideoService(VideoStore store, VideoProperties props, VideoPipeline pipeline,
            VideoKbSyncService kbSync, VideoQaService qaService, VideoChunker chunker,
            OrgScopeService orgScope, OrgRepository orgRepository, TaskPersistence persistence,
            ObjectProvider<ObjectStorageService> storageProvider) {
        this.store = store;
        this.props = props;
        this.pipeline = pipeline;
        this.kbSync = kbSync;
        this.qaService = qaService;
        this.chunker = chunker;
        this.orgScope = orgScope;
        this.orgRepository = orgRepository;
        this.persistence = persistence;
        this.storageProvider = storageProvider;
    }

    // ------------------------------------------------------------------ viewers

    public Viewer viewerFor(PilotUserPrincipal user) {
        if (user == null) {
            throw new AccessDeniedException("未登录");
        }
        OrgScope scope = orgScope.scopeFor(user);
        String projectId = user.projectId() != null && !user.projectId().isBlank()
                ? user.projectId() : DEFAULT_PROJECT;
        String orgId;
        try {
            orgId = orgScope.primaryOrgId(user);
        } catch (RuntimeException e) {
            orgId = null;
        }
        return new Viewer(user.tenantId(), projectId, orgId, user.userId(), user.username(),
                user.displayName(), user.role(), "HUMAN", scope.all(), scope.orgIds());
    }

    /** 数字员工工具上下文：租户/项目/组织由内部令牌解出；工具为只读角色，orgId 为空表示租户范围。 */
    public Viewer viewerFor(BidToolContext context) {
        String projectId = context.projectId() != null && !context.projectId().isBlank()
                ? context.projectId() : DEFAULT_PROJECT;
        boolean allOrg = context.orgId() == null || context.orgId().isBlank();
        Set<String> orgIds = Set.of();
        if (!allOrg) {
            Set<String> ids = new LinkedHashSet<>();
            try {
                ids.addAll(orgRepository.subtreeIds(context.tenantId(), context.orgId()));
            } catch (RuntimeException ignored) {
                // 组织查询失败时退化为直接匹配当前组织
            }
            if (ids.isEmpty()) {
                ids.add(context.orgId());
            }
            orgIds = ids;
        }
        String actor = context.taskId() == null || context.taskId().isBlank()
                ? "gateway" : "tool:" + context.taskId();
        return new Viewer(context.tenantId(), projectId, null, actor, actor, "数字员工", "ANALYST", "AGENT",
                allOrg, orgIds);
    }

    // -------------------------------------------------------------------- list

    public Map<String, Object> list(Viewer v, String query, String category, String status, Integer limit) {
        requireEnabled();
        requireInternal(v);
        int lim = limit == null ? 50 : Math.min(200, Math.max(1, limit));
        String keyword = query == null || query.isBlank() ? null : query.trim();
        String normalizedCategory = category == null || category.isBlank()
                ? null : VideoMockLibrary.normalizeCategory(category);
        String normalizedStatus = status == null || status.isBlank()
                ? null : status.trim().toUpperCase(Locale.ROOT);
        List<VideoStore.Asset> assets = store.listAssets(v.tenantId(), normalizedCategory, normalizedStatus,
                keyword, lim).stream().filter(a -> canSee(v, a)).toList();
        List<Map<String, Object>> items = new ArrayList<>();
        for (VideoStore.Asset asset : assets) {
            Map<String, Object> item = assetView(asset);
            item.put("job", store.latestJob(v.tenantId(), asset.assetId()).map(VideoService::jobMap).orElse(null));
            items.add(item);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", items.size());
        out.put("items", items);
        return out;
    }

    // ------------------------------------------------------------------ upload

    public Map<String, Object> presignUpload(Viewer v, VideoDtos.UploadRequest req) {
        requireEnabled();
        requireInternal(v);
        if (!v.uploader()) {
            throw new AccessDeniedException("当前角色不能上传视频（需要 ADMIN/ANALYST/SUBMITTER）");
        }
        ObjectStorageService storage = requireStorage();
        String filename = safeFilename(req.filename());
        String ext = VideoPipeline.extensionOf(filename);
        String contentType = VIDEO_TYPES.get(ext);
        if (contentType == null) {
            throw new VideoException(415, VideoException.TYPE_UNSUPPORTED,
                    "仅支持常见视频格式（mp4/mov/mkv/webm/avi/flv/wmv/mpeg/ts/3gp）：" + filename);
        }
        long size = req.sizeBytes() == null ? 0 : req.sizeBytes();
        if (size <= 0 || size > props.maxVideoBytes()) {
            throw new VideoException(413, VideoException.TOO_LARGE,
                    "视频大小超出范围：" + size + "，上限 " + props.maxVideoBytes() + " 字节");
        }
        if (req.sha256() == null || !req.sha256().matches("[0-9a-fA-F]{64}")) {
            throw VideoException.badRequest(VideoException.UPLOAD_INVALID, "sha256 须为 64 位十六进制字符串");
        }
        String projectId = resolveProject(v, req.projectId());
        String classification = normalizeClassification(req.classification());
        if ("restricted".equals(classification) && !(v.admin() || v.analyst())) {
            throw new AccessDeniedException("仅 ADMIN/ANALYST 可上传受限级视频");
        }
        String category = VideoMockLibrary.normalizeCategory(req.category());
        String title = req.title() == null || req.title().isBlank()
                ? stripExtension(filename) : req.title().trim();
        title = VideoJson.cut(title, 180);
        if (title == null || title.isBlank()) {
            title = filename;
        }
        String description = VideoJson.cut(req.description(), 1000);
        List<String> tags = normalizeTags(req.tags());
        String language = req.language() == null || req.language().isBlank()
                ? "zh" : req.language().trim().toLowerCase(Locale.ROOT);

        ensureBucket(storage);
        String assetId = "vid_" + VideoStore.newId();
        String storageKey = v.tenantId() + "/" + projectId + "/video/" + assetId + "/source." + ext;
        store.insertAsset(assetId, v.tenantId(), projectId, v.orgId(), title, description, category,
                VideoJson.write(tags), classification, filename, contentType, size,
                req.sha256().toLowerCase(Locale.ROOT), storageKey, language, v.userId(), v.displayName());
        ObjectStorageClient.PresignedUrl presigned;
        try {
            presigned = storage.presignPut(v.tenantId(), projectId, storageKey, contentType);
        } catch (ObjectStorageException e) {
            String message = "预签名失败：" + e.getMessage();
            store.updateAssetStatus(v.tenantId(), assetId, "FAILED", VideoException.STORAGE_UNAVAILABLE,
                    VideoStore.cut(message, 480));
            throw VideoException.storageUnavailable(message);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("assetId", assetId);
        out.put("storageKey", storageKey);
        out.put("method", "PUT");
        out.put("uploadUrl", presigned.url());
        out.put("expiresAt", presigned.expiresAt().toString());
        out.put("headers", Map.of("Content-Type", contentType));
        out.put("status", "UPLOADING");
        audit(v, "VIDEO_ASSET_UPLOAD_PRESIGNED", assetId,
                detail("filename", filename, "sizeBytes", size, "category", category,
                        "classification", classification));
        return out;
    }

    public Map<String, Object> completeUpload(Viewer v, String assetId) {
        requireEnabled();
        requireInternal(v);
        VideoStore.Asset asset = requireVisibleAsset(v, assetId);
        boolean owner = v.userId().equals(asset.ownerId());
        if (!(v.admin() || v.analyst() || owner)) {
            throw new AccessDeniedException("无权完成该视频的上传校验");
        }
        if (!"UPLOADING".equals(asset.status())) {
            return completionState(asset);
        }
        ObjectStorageService storage = requireStorage();
        try {
            storage.verifyUpload(asset.tenantId(), asset.projectId(), asset.storageKey(), asset.sizeBytes(),
                    asset.sha256(), asset.contentType(), props.maxVideoBytes());
        } catch (ObjectStorageException e) {
            String message = "上传校验失败：" + e.getMessage();
            store.updateAssetStatus(asset.tenantId(), assetId, "UPLOADING", e.code(),
                    VideoStore.cut(message, 480));
            audit(v, "VIDEO_ASSET_COMPLETED", assetId, detail("result", "FAILED", "code", e.code()));
            throw mapStorageError(e);
        }
        String jobId = "vjob_" + VideoStore.newId();
        store.updateAssetStatus(asset.tenantId(), assetId, "QUEUED", null, null);
        store.insertJob(jobId, assetId, asset.tenantId());
        pipeline.enqueue(asset.tenantId(), assetId, jobId);
        audit(v, "VIDEO_ASSET_COMPLETED", assetId, detail("result", "SUCCESS", "jobId", jobId));
        VideoStore.Asset updated = store.findAsset(asset.tenantId(), assetId).orElse(asset);
        return completionState(updated);
    }

    public Map<String, Object> reprocess(Viewer v, String assetId) {
        requireEnabled();
        requireInternal(v);
        VideoStore.Asset asset = requireVisibleAsset(v, assetId);
        boolean owner = v.userId().equals(asset.ownerId());
        if (!(v.admin() || v.analyst() || owner)) {
            throw new AccessDeniedException("无权重新解析该视频");
        }
        if ("UPLOADING".equals(asset.status())) {
            throw VideoException.conflict("视频尚未完成上传校验，无法重新解析");
        }
        if (PROCESSING_STATES.contains(asset.status())) {
            throw VideoException.conflict("视频正在解析中，请勿重复提交");
        }
        String jobId = "vjob_" + VideoStore.newId();
        store.updateAssetStatus(asset.tenantId(), assetId, "QUEUED", null, null);
        store.insertJob(jobId, assetId, asset.tenantId());
        pipeline.enqueue(asset.tenantId(), assetId, jobId);
        audit(v, "VIDEO_PROCESS_STARTED", assetId, detail("jobId", jobId, "reason", "REPROCESS"));
        VideoStore.Asset updated = store.findAsset(asset.tenantId(), assetId).orElse(asset);
        return completionState(updated);
    }

    // ------------------------------------------------------------------ detail

    public Map<String, Object> detail(Viewer v, String assetId) {
        requireEnabled();
        requireInternal(v);
        VideoStore.Asset asset = requireVisibleAsset(v, assetId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("asset", assetView(asset));
        out.put("playback", playback(asset));
        out.put("job", store.latestJob(v.tenantId(), assetId).map(VideoService::jobMap).orElse(null));
        out.put("transcript", store.listSegments(v.tenantId(), assetId).stream()
                .map(VideoService::segmentMap).toList());
        out.put("keyframes", keyframeViews(asset));
        out.put("analysis", store.findAnalysis(v.tenantId(), assetId).map(VideoService::analysisMap).orElse(null));
        out.put("reviews", store.listReviews(v.tenantId(), assetId, 20).stream()
                .map(VideoService::reviewMap).toList());
        out.put("chunks", store.listChunks(v.tenantId(), assetId).stream()
                .map(VideoService::chunkMap).toList());
        out.put("kbSyncs", store.listKbSyncs(v.tenantId(), assetId, 20).stream()
                .map(s -> kbSync.summary(s)).toList());
        out.put("capabilities", capabilities(v, asset));
        return out;
    }

    public Map<String, Object> describeForTool(Viewer v, String assetId) {
        requireEnabled();
        requireInternal(v);
        VideoStore.Asset asset = requireVisibleAsset(v, assetId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("asset", assetBrief(asset));
        out.put("job", store.latestJob(v.tenantId(), assetId).map(VideoService::jobMap).orElse(null));
        out.put("analysis", store.findAnalysis(v.tenantId(), assetId).map(VideoService::analysisMap).orElse(null));
        out.put("transcript", store.listSegments(v.tenantId(), assetId).stream().limit(200)
                .map(VideoService::segmentMap).toList());
        out.put("keyframes", store.listKeyframes(v.tenantId(), assetId).stream().limit(60)
                .map(k -> keyframeMap(k, null)).toList());
        List<VideoStore.Chunk> chunks = store.listChunks(v.tenantId(), assetId);
        out.put("chunkCount", chunks.size());
        out.put("chunks", chunks.stream().limit(100).map(VideoService::chunkMap).toList());
        return out;
    }

    // ------------------------------------------------------------------ update

    public Map<String, Object> update(Viewer v, String assetId, VideoDtos.UpdateRequest req) {
        requireEnabled();
        requireInternal(v);
        VideoStore.Asset asset = requireVisibleAsset(v, assetId);
        boolean owner = v.userId().equals(asset.ownerId());
        if (!(v.admin() || v.analyst() || owner)) {
            throw new AccessDeniedException("无权修改该视频");
        }
        String title = req.title() == null || req.title().isBlank()
                ? asset.title() : VideoJson.cut(req.title().trim(), 180);
        String description = req.description() == null
                ? asset.description() : VideoJson.cut(req.description(), 1000);
        String category = req.category() == null || req.category().isBlank()
                ? asset.category() : VideoMockLibrary.normalizeCategory(req.category());
        String classification = req.classification() == null || req.classification().isBlank()
                ? asset.classification() : normalizeClassification(req.classification());
        if (!classification.equals(asset.classification()) && "restricted".equals(classification)
                && !(v.admin() || v.analyst())) {
            throw new AccessDeniedException("仅 ADMIN/ANALYST 可调整为受限级");
        }
        String tagsJson = req.tags() == null ? asset.tagsJson() : VideoJson.write(normalizeTags(req.tags()));
        store.updateAssetMeta(v.tenantId(), assetId, title, description, category, tagsJson, classification);
        audit(v, "VIDEO_ASSET_UPDATED", assetId,
                detail("title", title, "category", category, "classification", classification));
        return detail(v, assetId);
    }

    public Map<String, Object> delete(Viewer v, String assetId) {
        requireEnabled();
        requireInternal(v);
        VideoStore.Asset asset = requireVisibleAsset(v, assetId);
        boolean owner = v.userId().equals(asset.ownerId());
        if (!(v.admin() || owner)) {
            throw new AccessDeniedException("仅上传人或管理员可删除视频");
        }
        if (PROCESSING_STATES.contains(asset.status())) {
            throw VideoException.conflict("视频正在解析中，请等待完成后再删除");
        }
        ObjectStorageService storage = storageOrNull();
        if (storage != null) {
            deleteQuietly(storage, asset.tenantId(), asset.projectId(), asset.storageKey());
            deleteQuietly(storage, asset.tenantId(), asset.projectId(), asset.subtitleKey());
            for (VideoStore.Keyframe keyframe : store.listKeyframes(v.tenantId(), assetId)) {
                deleteQuietly(storage, asset.tenantId(), asset.projectId(), keyframe.imageKey());
            }
            for (VideoStore.KbSync sync : store.listKbSyncs(v.tenantId(), assetId, 50)) {
                deleteQuietly(storage, asset.tenantId(), asset.projectId(), sync.packageKey());
            }
        }
        store.deleteAssetCascade(v.tenantId(), assetId);
        audit(v, "VIDEO_ASSET_DELETED", assetId, detail("filename", asset.filename(), "status", asset.status()));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("assetId", assetId);
        out.put("deleted", true);
        return out;
    }

    // ---------------------------------------------------------------- subtitle

    public Map<String, Object> presignSubtitle(Viewer v, String assetId, VideoDtos.SubtitleUploadRequest req) {
        requireEnabled();
        requireInternal(v);
        VideoStore.Asset asset = requireVisibleAsset(v, assetId);
        boolean owner = v.userId().equals(asset.ownerId());
        if (!(v.admin() || v.analyst() || owner)) {
            throw new AccessDeniedException("无权上传该视频的字幕");
        }
        if (PROCESSING_STATES.contains(asset.status())) {
            throw VideoException.conflict("视频正在解析中，请稍后再上传字幕");
        }
        ObjectStorageService storage = requireStorage();
        String filename = safeFilename(req.filename());
        String ext = VideoPipeline.extensionOf(filename);
        if (!Set.of("srt", "vtt", "txt").contains(ext)) {
            throw new VideoException(415, VideoException.TYPE_UNSUPPORTED,
                    "字幕仅支持 SRT、VTT 或 TXT 文件：" + filename);
        }
        long size = req.sizeBytes() == null ? 0 : req.sizeBytes();
        if (size <= 0 || size > MAX_SUBTITLE_BYTES) {
            throw new VideoException(413, VideoException.TOO_LARGE,
                    "字幕文件大小须在 1 字节到 " + MAX_SUBTITLE_BYTES + " 字节之间");
        }
        String contentType = switch (ext) {
            case "srt" -> "application/x-subrip";
            case "vtt" -> "text/vtt";
            default -> "text/plain";
        };
        ensureBucket(storage);
        String key = asset.tenantId() + "/" + asset.projectId() + "/video/" + assetId + "/subtitle." + ext;
        ObjectStorageClient.PresignedUrl presigned;
        try {
            presigned = storage.presignPut(asset.tenantId(), asset.projectId(), key, contentType);
        } catch (ObjectStorageException e) {
            throw VideoException.storageUnavailable("字幕上传预签名失败：" + e.getMessage());
        }
        store.updateAssetSubtitle(asset.tenantId(), assetId, key, filename);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("assetId", assetId);
        out.put("storageKey", key);
        out.put("filename", filename);
        out.put("method", "PUT");
        out.put("uploadUrl", presigned.url());
        out.put("expiresAt", presigned.expiresAt().toString());
        out.put("headers", Map.of("Content-Type", contentType));
        out.put("status", asset.status());
        audit(v, "VIDEO_SUBTITLE_PRESIGNED", assetId, detail("filename", filename, "sizeBytes", size));
        return out;
    }

    public Map<String, Object> completeSubtitle(Viewer v, String assetId, VideoDtos.SubtitleCompleteRequest req) {
        requireEnabled();
        requireInternal(v);
        VideoStore.Asset asset = requireVisibleAsset(v, assetId);
        boolean owner = v.userId().equals(asset.ownerId());
        if (!(v.admin() || v.analyst() || owner)) {
            throw new AccessDeniedException("无权完成该视频的字幕上传");
        }
        if (asset.subtitleKey() == null || asset.subtitleKey().isBlank()) {
            throw VideoException.badRequest(VideoException.UPLOAD_INVALID, "尚未申请字幕上传，请先调用字幕预签名接口");
        }
        if (PROCESSING_STATES.contains(asset.status())) {
            throw VideoException.conflict("视频正在解析中，请稍后再完成字幕上传");
        }
        ObjectStorageService storage = requireStorage();
        try {
            ObjectStorageClient.ObjectStat stat = storage.head(asset.tenantId(), asset.projectId(),
                    asset.subtitleKey());
            if (stat.size() <= 0 || stat.size() > MAX_SUBTITLE_BYTES) {
                throw new VideoException(413, VideoException.TOO_LARGE,
                        "字幕文件大小须在 1 字节到 " + MAX_SUBTITLE_BYTES + " 字节之间");
            }
        } catch (ObjectStorageException e) {
            throw mapStorageError(e);
        }
        boolean reprocess = req == null || req.reprocess() == null || req.reprocess();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("assetId", assetId);
        out.put("subtitleKey", asset.subtitleKey());
        out.put("subtitleFilename", asset.subtitleFilename());
        if (reprocess && Set.of("READY", "FAILED").contains(asset.status())) {
            String jobId = "vjob_" + VideoStore.newId();
            store.updateAssetStatus(asset.tenantId(), assetId, "QUEUED", null, null);
            store.insertJob(jobId, assetId, asset.tenantId());
            pipeline.enqueue(asset.tenantId(), assetId, jobId);
            out.put("status", "QUEUED");
            out.put("job", store.findJob(jobId).map(VideoService::jobMap).orElse(null));
            audit(v, "VIDEO_PROCESS_STARTED", assetId, detail("jobId", jobId, "reason", "SUBTITLE"));
        } else {
            out.put("status", asset.status());
            out.put("job", null);
        }
        audit(v, "VIDEO_SUBTITLE_COMPLETED", assetId, detail("filename", asset.subtitleFilename()));
        return out;
    }

    // ------------------------------------------------------------------ review

    public Map<String, Object> saveAnalysis(Viewer v, String assetId, VideoDtos.AnalysisSaveRequest req) {
        requireEnabled();
        requireInternal(v);
        if (!v.reviewer()) {
            throw new AccessDeniedException("仅 ADMIN/ANALYST/APPROVER 可修订解析结论");
        }
        VideoStore.Asset asset = requireVisibleAsset(v, assetId);
        if (!"READY".equals(asset.status())) {
            throw new VideoException(409, VideoException.ANALYSIS_NOT_READY, "视频尚未解析完成，不能修订结论");
        }
        VideoStore.Analysis existing = store.findAnalysis(v.tenantId(), assetId)
                .orElseThrow(() -> new VideoException(409, VideoException.ANALYSIS_NOT_READY, "尚未生成解析结论"));
        String kind = normalizeKind(req.kind(), existing.kind());
        String summary = req.summary() == null ? existing.summary() : VideoJson.cut(req.summary(), 5000);
        String topicsJson = req.topics() == null
                ? existing.topicsJson() : VideoJson.write(normalizeList(req.topics(), 100));
        String chaptersJson = req.chapters() == null
                ? existing.chaptersJson() : VideoJson.write(normalizeList(req.chapters(), 100));
        String knowledgePointsJson = req.knowledgePoints() == null
                ? existing.knowledgePointsJson() : VideoJson.write(normalizeList(req.knowledgePoints(), 100));
        String actionsJson = req.actions() == null
                ? existing.actionsJson() : VideoJson.write(normalizeList(req.actions(), 100));
        String decisionsJson = req.decisions() == null
                ? existing.decisionsJson() : VideoJson.write(normalizeList(req.decisions(), 100));
        String keyClipsJson = req.keyClips() == null
                ? existing.keyClipsJson() : VideoJson.write(normalizeList(req.keyClips(), 100));
        String quizJson = req.quiz() == null
                ? existing.quizJson() : VideoJson.write(normalizeList(req.quiz(), 100));
        int updated = store.updateAnalysisDraft(v.tenantId(), assetId, kind, summary, topicsJson,
                chaptersJson, knowledgePointsJson, actionsJson, decisionsJson, keyClipsJson, quizJson);
        if (updated == 0) {
            throw new VideoException(409, VideoException.ANALYSIS_NOT_READY, "尚未生成解析结论");
        }
        VideoStore.Analysis saved = store.findAnalysis(v.tenantId(), assetId).orElse(existing);

        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("kind", saved.kind());
        snapshot.put("summary", saved.summary());
        snapshot.put("topics", VideoJson.list(topicsJson));
        snapshot.put("chapters", VideoJson.list(chaptersJson));
        snapshot.put("knowledgePoints", VideoJson.list(knowledgePointsJson));
        snapshot.put("actions", VideoJson.list(actionsJson));
        snapshot.put("decisions", VideoJson.list(decisionsJson));
        snapshot.put("keyClips", VideoJson.list(keyClipsJson));
        snapshot.put("quiz", VideoJson.list(quizJson));
        store.insertReview(v.tenantId(), assetId, "SAVE", req.comment(), v.userId(), v.displayName(),
                VideoJson.write(snapshot));

        // 结论修订后重建知识切片，切片保留新的 manualRevision 与章节结构
        List<VideoStore.SegmentDraft> segDrafts = store.listSegments(v.tenantId(), assetId).stream()
                .map(s -> new VideoStore.SegmentDraft(s.startMs(), s.endMs(), s.speaker(), s.text(), s.source()))
                .toList();
        List<VideoStore.KeyframeDraft> kfDrafts = store.listKeyframes(v.tenantId(), assetId).stream()
                .map(k -> new VideoStore.KeyframeDraft(k.timeMs(), k.imageKey(), k.ocrText(), k.caption(),
                        k.sceneLabel(), k.source()))
                .toList();
        String modelVersion = saved.model() != null && !saved.model().isBlank()
                ? saved.generator() + ":" + saved.model() : saved.generator();
        List<VideoStore.ChunkDraft> chunks = chunker.chunk(segDrafts, kfDrafts,
                VideoJson.list(chaptersJson), modelVersion, saved.manualRevision(), props);
        store.replaceChunks(v.tenantId(), assetId, asset.orgId(), chunks);
        audit(v, "VIDEO_ANALYSIS_SAVE", assetId,
                detail("manualRevision", saved.manualRevision(), "kind", saved.kind(), "chunkCount", chunks.size()));
        return analysisMap(saved);
    }

    public Map<String, Object> confirmAnalysis(Viewer v, String assetId, VideoDtos.ConfirmRequest req) {
        requireEnabled();
        requireInternal(v);
        if (!v.reviewer()) {
            throw new AccessDeniedException("仅 ADMIN/ANALYST/APPROVER 可确认解析结论");
        }
        VideoStore.Asset asset = requireVisibleAsset(v, assetId);
        if (!"READY".equals(asset.status())) {
            throw new VideoException(409, VideoException.ANALYSIS_NOT_READY, "视频尚未解析完成，不能确认结论");
        }
        VideoStore.Analysis existing = store.findAnalysis(v.tenantId(), assetId)
                .orElseThrow(() -> new VideoException(409, VideoException.ANALYSIS_NOT_READY, "尚未生成解析结论"));
        int updated = store.confirmAnalysis(v.tenantId(), assetId, v.userId(), v.displayName());
        if (updated == 0) {
            throw new VideoException(409, VideoException.ANALYSIS_CONFIRMED,
                    "解析结论已确认，如需修改请先保存修订后再确认");
        }
        VideoStore.Analysis confirmed = store.findAnalysis(v.tenantId(), assetId).orElse(existing);
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("kind", confirmed.kind());
        snapshot.put("summary", confirmed.summary());
        snapshot.put("chapters", VideoJson.list(confirmed.chaptersJson()));
        snapshot.put("decisions", VideoJson.list(confirmed.decisionsJson()));
        snapshot.put("actions", VideoJson.list(confirmed.actionsJson()));
        store.insertReview(v.tenantId(), assetId, "CONFIRM", req == null ? null : req.comment(),
                v.userId(), v.displayName(), VideoJson.write(snapshot));
        audit(v, "VIDEO_ANALYSIS_CONFIRM", assetId,
                detail("manualRevision", confirmed.manualRevision(), "kind", confirmed.kind()));
        Map<String, Object> kbResult = null;
        try {
            kbResult = kbSync.autoAfterConfirm(asset, v.userId(), v.displayName());
        } catch (RuntimeException e) {
            log.warn("auto kb export after confirm failed for {}: {}", assetId, e.getMessage());
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("assetId", assetId);
        out.put("status", "CONFIRMED");
        out.put("reviewedBy", confirmed.reviewedBy());
        out.put("reviewedByName", confirmed.reviewedByName());
        out.put("reviewedAt", confirmed.reviewedAt());
        out.put("kbSync", kbResult);
        return out;
    }

    // ------------------------------------------------------------------ kb sync

    public Map<String, Object> kbSync(Viewer v, String assetId, VideoDtos.KbSyncRequest req) {
        requireEnabled();
        requireInternal(v);
        if (!(v.admin() || v.analyst())) {
            throw new AccessDeniedException("仅 ADMIN/ANALYST 可同步到知识库");
        }
        VideoStore.Asset asset = requireVisibleAsset(v, assetId);
        return kbSync.create(asset, req.mode(), req.knowledgebaseId(), req.documentId(), req.comment(),
                v.userId(), v.displayName(), v.actorType());
    }

    public Map<String, Object> kbSyncPackage(Viewer v, String assetId, String syncId) {
        requireEnabled();
        requireInternal(v);
        VideoStore.Asset asset = requireVisibleAsset(v, assetId);
        VideoStore.KbSync sync = store.findKbSync(v.tenantId(), assetId, syncId)
                .orElseThrow(() -> new VideoException(404, VideoException.KB_SYNC_NOT_FOUND,
                        "同步记录不存在：" + syncId));
        if (sync.packageText() == null || sync.packageText().isBlank()) {
            throw new VideoException(404, VideoException.KB_SYNC_NOT_FOUND, "同步包内容不存在：" + syncId);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("syncId", syncId);
        out.put("assetId", asset.assetId());
        out.put("filename", "video-" + assetId + "-" + syncId + ".jsonl");
        out.put("content", sync.packageText());
        return out;
    }

    // ------------------------------------------------------------------- qa

    public Map<String, Object> qa(Viewer v, String assetId, VideoDtos.QaRequest req) {
        requireEnabled();
        requireInternal(v);
        VideoStore.Asset asset = requireVisibleAsset(v, assetId);
        if (!"READY".equals(asset.status())) {
            throw new VideoException(409, VideoException.ANALYSIS_NOT_READY, "视频尚未解析完成，暂不可问答");
        }
        return qaService.ask(v.tenantId(), v.userId(), v.actorType(), asset, req.query(), req.topK(),
                req.useQianfan(), req.knowledgebaseIds());
    }

    public Map<String, Object> search(Viewer v, String query, String assetId, Integer limit) {
        requireEnabled();
        requireInternal(v);
        String q = query == null ? "" : query.trim();
        int lim = limit == null ? 12 : Math.min(50, Math.max(1, limit));
        Map<String, Object> out;
        if (q.isEmpty()) {
            out = new LinkedHashMap<>();
            out.put("query", "");
            out.put("total", 0);
            out.put("matches", List.of());
            return out;
        }
        List<VideoStore.Asset> assets;
        if (assetId != null && !assetId.isBlank()) {
            assets = List.of(requireVisibleAsset(v, assetId));
        } else {
            assets = store.listAssets(v.tenantId(), null, "READY", null, 200).stream()
                    .filter(a -> canSee(v, a)).toList();
        }
        out = qaService.search(assets, q, lim);
        audit(v, "VIDEO_SEARCH", assetId == null || assetId.isBlank() ? "all" : assetId,
                detail("queryLength", q.length(), "resultCount", out.get("total")));
        return out;
    }

    // ---------------------------------------------------------------- access

    private void requireEnabled() {
        if (!props.enabled()) {
            throw new VideoException(503, VideoException.DISABLED, "视频知识模块未启用（inloe.video.enabled=false）");
        }
    }

    private static void requireInternal(Viewer v) {
        if (v.supplier()) {
            throw new AccessDeniedException("视频知识模块仅对内部人员开放");
        }
    }

    private boolean canSee(Viewer v, VideoStore.Asset asset) {
        if (!v.tenantId().equals(asset.tenantId())) {
            return false;
        }
        if (v.supplier()) {
            return false;
        }
        if (v.admin()) {
            return true;
        }
        boolean privileged = v.analyst() || (asset.ownerId() != null && asset.ownerId().equals(v.userId()));
        if ("restricted".equals(asset.classification()) && !privileged) {
            return false;
        }
        if (v.allOrg()) {
            return true;
        }
        if (asset.orgId() == null || asset.orgId().isBlank()) {
            return true;
        }
        return v.orgIds().contains(asset.orgId());
    }

    private VideoStore.Asset requireVisibleAsset(Viewer v, String assetId) {
        if (assetId == null || assetId.isBlank()) {
            throw VideoException.notFound(assetId);
        }
        VideoStore.Asset asset = store.findAsset(v.tenantId(), assetId)
                .orElseThrow(() -> VideoException.notFound(assetId));
        if (!canSee(v, asset)) {
            throw VideoException.notFound(assetId);
        }
        return asset;
    }

    // ---------------------------------------------------------------- helpers

    private ObjectStorageService requireStorage() {
        ObjectStorageService storage = storageProvider.getIfAvailable();
        if (storage == null) {
            throw VideoException.storageUnavailable(
                    "对象存储未启用，无法上传视频（inloe.object-storage.enabled=false）");
        }
        return storage;
    }

    private ObjectStorageService storageOrNull() {
        return storageProvider.getIfAvailable();
    }

    private static void ensureBucket(ObjectStorageService storage) {
        try {
            storage.ensureBucket();
        } catch (ObjectStorageException e) {
            throw VideoException.storageUnavailable("对象存储不可用：" + e.getMessage());
        }
    }

    private static VideoException mapStorageError(ObjectStorageException e) {
        return switch (e.code()) {
            case ObjectStorageException.OBJECT_TOO_LARGE ->
                    new VideoException(413, VideoException.TOO_LARGE, e.getMessage());
            case ObjectStorageException.OBJECT_NOT_FOUND ->
                    new VideoException(400, VideoException.UPLOAD_INVALID, "未找到已上传对象，请重新上传：" + e.getMessage());
            case ObjectStorageException.OBJECT_SIZE_MISMATCH,
                 ObjectStorageException.OBJECT_CONTENT_TYPE_MISMATCH,
                 ObjectStorageException.OBJECT_HASH_MISMATCH ->
                    new VideoException(400, VideoException.UPLOAD_INVALID, e.getMessage());
            case ObjectStorageException.SCOPE_DENIED ->
                    new VideoException(403, VideoException.FORBIDDEN, e.getMessage());
            default -> VideoException.storageUnavailable("对象存储异常：" + e.getMessage());
        };
    }

    private String resolveProject(Viewer v, String requested) {
        String trimmed = requested == null ? "" : requested.trim();
        if (!trimmed.isEmpty()) {
            if (!v.admin() && !trimmed.equals(v.projectId())) {
                throw new AccessDeniedException("不能向其他项目上传视频");
            }
            return trimmed;
        }
        return v.projectId();
    }

    private static String normalizeClassification(String raw) {
        String value = raw == null || raw.isBlank() ? "internal" : raw.trim().toLowerCase(Locale.ROOT);
        if (!Set.of("public", "internal", "restricted").contains(value)) {
            throw VideoException.badRequest(VideoException.UPLOAD_INVALID,
                    "密级只能是 public、internal 或 restricted");
        }
        return value;
    }

    private static String normalizeKind(String raw, String fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback == null || fallback.isBlank() ? "GENERAL" : fallback;
        }
        String kind = raw.trim().toUpperCase(Locale.ROOT);
        if (Set.of("MEETING", "TRAINING", "GENERAL").contains(kind)) {
            return kind;
        }
        return fallback == null || fallback.isBlank() ? "GENERAL" : fallback;
    }

    private static List<String> normalizeTags(List<String> raw) {
        List<String> out = new ArrayList<>();
        if (raw == null) {
            return out;
        }
        for (String tag : raw) {
            if (tag == null) {
                continue;
            }
            String value = tag.trim();
            if (value.isEmpty()) {
                continue;
            }
            if (value.length() > 40) {
                value = value.substring(0, 40);
            }
            if (!out.contains(value)) {
                out.add(value);
            }
            if (out.size() >= 20) {
                break;
            }
        }
        return out;
    }

    private static List<Map<String, Object>> normalizeList(List<Map<String, Object>> raw, int max) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (raw == null) {
            return out;
        }
        for (Map<String, Object> item : raw) {
            if (item == null) {
                continue;
            }
            out.add(new LinkedHashMap<>(item));
            if (out.size() >= max) {
                break;
            }
        }
        return out;
    }

    private static String safeFilename(String raw) {
        if (raw == null) {
            throw VideoException.badRequest(VideoException.UPLOAD_INVALID, "文件名不能为空");
        }
        String normalized = raw.replace('\\', '/');
        String name = normalized.substring(normalized.lastIndexOf('/') + 1).trim();
        if (name.isEmpty()) {
            throw VideoException.badRequest(VideoException.UPLOAD_INVALID, "文件名不能为空");
        }
        return name.length() > 255 ? name.substring(0, 255) : name;
    }

    private static String stripExtension(String filename) {
        int idx = filename.lastIndexOf('.');
        return idx > 0 ? filename.substring(0, idx) : filename;
    }

    private Map<String, Object> completionState(VideoStore.Asset asset) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("assetId", asset.assetId());
        out.put("status", asset.status());
        out.put("job", store.latestJob(asset.tenantId(), asset.assetId()).map(VideoService::jobMap).orElse(null));
        return out;
    }

    private Map<String, Object> playback(VideoStore.Asset asset) {
        Map<String, Object> out = new LinkedHashMap<>();
        ObjectStorageService storage = storageOrNull();
        if (storage == null) {
            out.put("url", null);
            out.put("expiresAt", null);
            out.put("error", "对象存储未启用");
            return out;
        }
        try {
            ObjectStorageClient.PresignedUrl presigned = storage.presignGet(asset.tenantId(), asset.projectId(),
                    asset.storageKey());
            out.put("url", presigned.url());
            out.put("expiresAt", presigned.expiresAt().toString());
            out.put("error", null);
        } catch (RuntimeException e) {
            out.put("url", null);
            out.put("expiresAt", null);
            out.put("error", VideoModelClient.safeMessage(e));
        }
        return out;
    }

    private List<Map<String, Object>> keyframeViews(VideoStore.Asset asset) {
        ObjectStorageService storage = storageOrNull();
        List<Map<String, Object>> out = new ArrayList<>();
        for (VideoStore.Keyframe keyframe : store.listKeyframes(asset.tenantId(), asset.assetId())) {
            String imageUrl = null;
            if (storage != null && keyframe.imageKey() != null && !keyframe.imageKey().isBlank()) {
                try {
                    imageUrl = storage.presignGet(asset.tenantId(), asset.projectId(), keyframe.imageKey()).url();
                } catch (RuntimeException ignored) {
                    imageUrl = null;
                }
            }
            out.add(keyframeMap(keyframe, imageUrl));
        }
        return out;
    }

    private Map<String, Object> capabilities(Viewer v, VideoStore.Asset asset) {
        boolean owner = v.userId().equals(asset.ownerId());
        boolean manage = v.admin() || v.analyst() || owner;
        Map<String, Object> caps = new LinkedHashMap<>();
        caps.put("canEdit", manage);
        caps.put("canDelete", v.admin() || owner);
        caps.put("canReprocess", manage && Set.of("READY", "FAILED").contains(asset.status()));
        caps.put("canUploadSubtitle", (v.admin() || v.analyst() || owner)
                && !PROCESSING_STATES.contains(asset.status()));
        caps.put("canReview", v.reviewer() && "READY".equals(asset.status()));
        caps.put("canKbSync", (v.admin() || v.analyst()) && "READY".equals(asset.status()));
        caps.put("canQa", "READY".equals(asset.status()));
        return caps;
    }

    // ------------------------------------------------------------ views/mappers

    private static Map<String, Object> assetView(VideoStore.Asset asset) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("assetId", asset.assetId());
        m.put("tenantId", asset.tenantId());
        m.put("projectId", asset.projectId());
        m.put("orgId", asset.orgId());
        m.put("title", asset.title());
        m.put("description", asset.description());
        m.put("category", asset.category());
        m.put("tags", VideoJson.strList(asset.tagsJson()));
        m.put("classification", asset.classification());
        m.put("filename", asset.filename());
        m.put("contentType", asset.contentType());
        m.put("sizeBytes", asset.sizeBytes());
        m.put("durationSeconds", asset.durationSeconds());
        m.put("durationTime", asset.durationSeconds() == null ? null
                : VideoMockLibrary.fmt(asset.durationSeconds() * 1000));
        m.put("width", asset.width());
        m.put("height", asset.height());
        m.put("sha256", asset.sha256());
        m.put("subtitleFilename", asset.subtitleFilename());
        m.put("hasSubtitle", asset.subtitleKey() != null && !asset.subtitleKey().isBlank());
        m.put("status", asset.status());
        m.put("errorCode", asset.errorCode());
        m.put("errorMessage", asset.errorMessage());
        m.put("language", asset.language());
        m.put("ownerId", asset.ownerId());
        m.put("ownerName", asset.ownerName());
        m.put("createdAt", asset.createdAt());
        m.put("updatedAt", asset.updatedAt());
        return m;
    }

    private static Map<String, Object> assetBrief(VideoStore.Asset asset) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("assetId", asset.assetId());
        m.put("title", asset.title());
        m.put("description", asset.description());
        m.put("category", asset.category());
        m.put("tags", VideoJson.strList(asset.tagsJson()));
        m.put("classification", asset.classification());
        m.put("filename", asset.filename());
        m.put("contentType", asset.contentType());
        m.put("sizeBytes", asset.sizeBytes());
        m.put("durationSeconds", asset.durationSeconds());
        m.put("durationTime", asset.durationSeconds() == null ? null
                : VideoMockLibrary.fmt(asset.durationSeconds() * 1000));
        m.put("width", asset.width());
        m.put("height", asset.height());
        m.put("subtitleFilename", asset.subtitleFilename());
        m.put("status", asset.status());
        m.put("errorCode", asset.errorCode());
        m.put("errorMessage", asset.errorMessage());
        m.put("language", asset.language());
        m.put("ownerName", asset.ownerName());
        m.put("createdAt", asset.createdAt());
        m.put("updatedAt", asset.updatedAt());
        return m;
    }

    private static Map<String, Object> jobMap(VideoStore.Job job) {
        if (job == null) {
            return null;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("jobId", job.jobId());
        m.put("assetId", job.assetId());
        m.put("stage", job.stage());
        m.put("status", job.status());
        m.put("progress", job.progress());
        m.put("message", job.message());
        m.put("errorCode", job.errorCode());
        m.put("errorMessage", job.errorMessage());
        m.put("startedAt", job.startedAt());
        m.put("finishedAt", job.finishedAt());
        m.put("createdAt", job.createdAt());
        m.put("updatedAt", job.updatedAt());
        return m;
    }

    private static Map<String, Object> segmentMap(VideoStore.Segment seg) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("segmentId", seg.segmentId());
        m.put("seq", seg.seq());
        m.put("startMs", seg.startMs());
        m.put("endMs", seg.endMs());
        m.put("startTime", VideoMockLibrary.fmt(seg.startMs()));
        m.put("endTime", VideoMockLibrary.fmt(seg.endMs()));
        m.put("speaker", seg.speaker());
        m.put("text", seg.text());
        m.put("source", seg.source());
        return m;
    }

    private static Map<String, Object> keyframeMap(VideoStore.Keyframe keyframe, String imageUrl) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("keyframeId", keyframe.keyframeId());
        m.put("seq", keyframe.seq());
        m.put("timeMs", keyframe.timeMs());
        m.put("time", VideoMockLibrary.fmt(keyframe.timeMs()));
        m.put("imageUrl", imageUrl);
        m.put("ocrText", keyframe.ocrText());
        m.put("caption", keyframe.caption());
        m.put("sceneLabel", keyframe.sceneLabel());
        m.put("source", keyframe.source());
        return m;
    }

    private static Map<String, Object> analysisMap(VideoStore.Analysis a) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("assetId", a.assetId());
        m.put("kind", a.kind());
        m.put("summary", a.summary());
        m.put("topics", VideoJson.list(a.topicsJson()));
        m.put("chapters", VideoJson.list(a.chaptersJson()));
        m.put("knowledgePoints", VideoJson.list(a.knowledgePointsJson()));
        m.put("actions", VideoJson.list(a.actionsJson()));
        m.put("decisions", VideoJson.list(a.decisionsJson()));
        m.put("keyClips", VideoJson.list(a.keyClipsJson()));
        m.put("quiz", VideoJson.list(a.quizJson()));
        m.put("generator", a.generator());
        m.put("modelProviderId", a.modelProviderId());
        m.put("model", a.model());
        m.put("promptVersion", a.promptVersion());
        m.put("status", a.status());
        m.put("manualRevision", a.manualRevision());
        m.put("reviewedBy", a.reviewedBy());
        m.put("reviewedByName", a.reviewedByName());
        m.put("reviewedAt", a.reviewedAt());
        m.put("createdAt", a.createdAt());
        m.put("updatedAt", a.updatedAt());
        return m;
    }

    private static Map<String, Object> reviewMap(VideoStore.Review r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("reviewId", r.reviewId());
        m.put("action", r.action());
        m.put("comment", r.comment());
        m.put("actorId", r.actorId());
        m.put("actorName", r.actorName());
        m.put("snapshot", VideoJson.object(r.snapshotJson()));
        m.put("createdAt", r.createdAt());
        return m;
    }

    private static Map<String, Object> chunkMap(VideoStore.Chunk c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("chunkId", c.chunkId());
        m.put("seq", c.seq());
        m.put("kind", c.kind());
        m.put("title", c.title());
        m.put("text", c.text());
        m.put("charCount", c.charCount());
        m.put("startMs", c.startMs());
        m.put("endMs", c.endMs());
        m.put("startTime", VideoMockLibrary.fmt(c.startMs()));
        m.put("endTime", VideoMockLibrary.fmt(c.endMs()));
        m.put("speaker", c.speaker());
        m.put("keyframeSeq", c.keyframeSeq());
        m.put("keyframeTimeMs", c.keyframeTimeMs());
        m.put("transcriptSeq", c.transcriptSeq());
        m.put("modelVersion", c.modelVersion());
        m.put("manualRevision", c.manualRevision());
        return m;
    }

    private static void deleteQuietly(ObjectStorageService storage, String tenantId, String projectId,
            String key) {
        if (key == null || key.isBlank()) {
            return;
        }
        try {
            storage.delete(tenantId, projectId, key);
        } catch (RuntimeException ignored) {
            // 对象删除失败不阻断资产删除
        }
    }

    private static Map<String, Object> detail(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            m.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return m;
    }

    private void audit(Viewer v, String action, String object, Map<String, Object> detail) {
        try {
            persistence.recordAudit(v.tenantId(), v.userId(), v.actorType(), action, object, detail);
        } catch (RuntimeException e) {
            log.warn("audit {} of {} failed: {}", action, object, e.getMessage());
        }
    }

    /** 供工具层复用：列表即带权限过滤的可见资产。 */
    public Map<String, Object> listForTool(Viewer v, String query, String category, String status, Integer limit) {
        return list(v, query, category, status, limit);
    }

    public Optional<VideoStore.Asset> findVisible(Viewer v, String assetId) {
        requireEnabled();
        requireInternal(v);
        return store.findAsset(v.tenantId(), assetId).filter(a -> canSee(v, a));
    }
}
