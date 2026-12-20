package com.inloe.poc.video;

import com.inloe.poc.knowledge.QianfanKnowledgeClient;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.CreatedChunk;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.DocumentListResponse;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.DocumentView;
import com.inloe.poc.knowledge.QianfanKnowledgeException;
import com.inloe.poc.persistence.TaskPersistence;
import com.inloe.poc.storage.ObjectStorageService;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * 千帆知识库集成：把人工确认后的视频知识切片打包成 JSONL（每行一个切片，携带 videoId / 起止时间 /
 * 关键帧 / 模型版本 / 人工修订次数），支持导出下载、推送到配置的写入端点、登记外部知识库文档映射，
 * 以及通过千帆 8847 OpenAPI 的 CreateChunk/DeleteChunk 直接写入目标知识库已有文档（需指定承载文档）。
 */
@Service
public class VideoKbSyncService {

    private static final Logger log = LoggerFactory.getLogger(VideoKbSyncService.class);
    public static final String FORMAT_VERSION = "video-kb/v1";

    private final VideoStore store;
    private final VideoProperties props;
    private final ObjectProvider<ObjectStorageService> storageProvider;
    private final TaskPersistence persistence;
    private final QianfanKnowledgeClient qianfanClient;
    private final HttpClient http;

    public VideoKbSyncService(VideoStore store, VideoProperties props,
            ObjectProvider<ObjectStorageService> storageProvider, TaskPersistence persistence,
            QianfanKnowledgeClient qianfanClient) {
        this.store = store;
        this.props = props;
        this.storageProvider = storageProvider;
        this.persistence = persistence;
        this.qianfanClient = qianfanClient;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    public Map<String, Object> create(VideoStore.Asset asset, String modeRaw, String knowledgebaseId,
            String documentId, String comment, String actorId, String actorName, String actorType) {
        String mode = modeRaw == null || modeRaw.isBlank() ? "EXPORT" : modeRaw.trim().toUpperCase(Locale.ROOT);
        if (!Set.of("EXPORT", "PUSH", "REGISTER", "QIANFAN").contains(mode)) {
            throw VideoException.badRequest(VideoException.UPLOAD_INVALID,
                    "同步模式只能是 EXPORT、PUSH、REGISTER 或 QIANFAN");
        }
        VideoStore.Analysis analysis = store.findAnalysis(asset.tenantId(), asset.assetId())
                .orElseThrow(() -> new VideoException(409, VideoException.ANALYSIS_REQUIRED,
                        "尚未生成解析结论，不能同步到知识库"));
        if (!"CONFIRMED".equals(analysis.status())) {
            throw new VideoException(409, VideoException.ANALYSIS_REQUIRED,
                    "请先人工确认解析结论后再同步到知识库");
        }
        List<VideoStore.Chunk> chunks = store.listChunks(asset.tenantId(), asset.assetId());
        if (chunks.isEmpty()) {
            throw new VideoException(409, VideoException.STATE_CONFLICT, "尚未生成知识切片，请先完成解析");
        }
        String kbId = trimToNull(knowledgebaseId);
        String requestedDocId = trimToNull(documentId);
        if ("REGISTER".equals(mode) && (kbId == null || requestedDocId == null)) {
            throw VideoException.badRequest(VideoException.KB_REGISTER_INVALID,
                    "REGISTER 模式须提供 knowledgebaseId 与 documentId（外部千帆知识库文档映射）");
        }
        if ("PUSH".equals(mode) && props.kbSyncPushUrl().isEmpty()) {
            throw VideoException.unavailable(VideoException.KB_PUSH_UNCONFIGURED,
                    "未配置知识库推送端点（INLOE_VIDEO_KB_PUSH_URL），可使用 QIANFAN 直接写入千帆知识库、EXPORT 导出 JSONL 或 REGISTER 登记映射");
        }
        if ("QIANFAN".equals(mode) && kbId == null) {
            throw VideoException.badRequest(VideoException.KB_QIANFAN_INVALID,
                    "QIANFAN 模式须提供 knowledgebaseId（目标千帆知识库 ID）");
        }
        String targetDocId = requestedDocId;
        if ("QIANFAN".equals(mode)) {
            if (!qianfanClient.configured()) {
                throw VideoException.unavailable(VideoException.KB_QIANFAN_UNCONFIGURED,
                        "千帆知识库通道未配置（INLOE_QIANFAN_KB_BASE_URL / INLOE_QIANFAN_ACCESS_KEY / INLOE_QIANFAN_SECRET_KEY）");
            }
            targetDocId = resolveQianfanDocument(kbId, requestedDocId);
        }

        String packageText = buildPackage(asset, analysis, chunks);
        String syncId = "vkb_" + VideoStore.newId();
        String packageKey = storePackage(asset, syncId, packageText);
        String status;
        String message;
        if ("PUSH".equals(mode)) {
            try {
                push(asset, kbId, targetDocId, syncId, chunks.size(), packageText);
                status = "PUSHED";
                message = "已推送 JSONL 同步包到知识库写入端点（" + chunks.size() + " 条切片）";
            } catch (RuntimeException e) {
                String error = VideoModelClient.safeMessage(e);
                String failMessage = "推送失败：" + error + "；可改用 EXPORT 导出 JSONL";
                store.insertKbSync(syncId, asset.assetId(), asset.tenantId(), mode, "FAILED", kbId, targetDocId,
                        chunks.size(), packageKey, packageText, failMessage, actorId, actorName);
                audit(asset.tenantId(), actorId, actorType, asset.assetId(), mode, syncId, chunks.size(),
                        "FAILED", kbId, targetDocId);
                throw new VideoException(502, VideoException.KB_PUSH_FAILED, failMessage);
            }
        } else if ("QIANFAN".equals(mode)) {
            try {
                synchronizeQianfanChunks(asset, kbId, targetDocId, syncId, chunks);
                status = "SYNCED";
                message = "已直接写入千帆知识库（" + chunks.size() + " 条切片，承载文档：" + targetDocId + "）";
            } catch (RuntimeException e) {
                String error = VideoModelClient.safeMessage(e);
                String failMessage = "写入千帆知识库失败：" + error;
                store.insertKbSync(syncId, asset.assetId(), asset.tenantId(), mode, "FAILED", kbId, targetDocId,
                        chunks.size(), packageKey, packageText, failMessage, actorId, actorName);
                audit(asset.tenantId(), actorId, actorType, asset.assetId(), mode, syncId, chunks.size(),
                        "FAILED", kbId, targetDocId);
                int errorStatus = e instanceof QianfanKnowledgeException q
                        && QianfanKnowledgeException.TIMEOUT.equals(q.code()) ? 504 : 502;
                throw new VideoException(errorStatus, VideoException.KB_QIANFAN_SYNC_FAILED, failMessage);
            }
        } else if ("REGISTER".equals(mode)) {
            status = "REGISTERED";
            message = "已登记千帆知识库文档映射（未调用平台写入接口，需由外部同步包完成入库）";
        } else {
            status = "PACKAGED";
            message = "已生成 JSONL 同步包（" + chunks.size() + " 条切片），可下载后导入千帆知识库";
        }
        if (comment != null && !comment.isBlank()) {
            message = message + "；备注：" + comment.trim();
        }
        store.insertKbSync(syncId, asset.assetId(), asset.tenantId(), mode, status, kbId, targetDocId, chunks.size(),
                packageKey, packageText, message, actorId, actorName);
        audit(asset.tenantId(), actorId, actorType, asset.assetId(), mode, syncId, chunks.size(), status, kbId,
                targetDocId);
        VideoStore.KbSync sync = store.findKbSync(asset.tenantId(), asset.assetId(), syncId)
                .orElseThrow(() -> new IllegalStateException("同步记录写入失败：" + syncId));
        return summary(sync);
    }

    private String resolveQianfanDocument(String knowledgebaseId, String requestedDocId) {
        DocumentListResponse response;
        try {
            response = qianfanClient.describeDocuments(knowledgebaseId, 1, 100);
        } catch (QianfanKnowledgeException e) {
            throw mapQianfanException(e, "查询千帆知识库文档失败：");
        }
        List<DocumentView> docs = response.items() == null ? List.of() : response.items();
        if (requestedDocId != null) {
            if (docs.isEmpty()) {
                throw new VideoException(409, VideoException.KB_QIANFAN_DOCUMENT_REQUIRED,
                        "目标千帆知识库暂无文档，填写的文档 ID 无法写入。请先在千帆平台向该知识库上传任意占位文档"
                                + "（8847 OpenAPI 未提供文档创建接口）后重试");
            }
            boolean found = docs.stream().anyMatch(doc -> requestedDocId.equals(doc.id()));
            if (!found && response.totalCount() <= docs.size()) {
                throw VideoException.badRequest(VideoException.KB_QIANFAN_DOCUMENT_INVALID,
                        "文档 ID 不属于目标千帆知识库：" + requestedDocId + "（知识库：" + knowledgebaseId + "）");
            }
            return requestedDocId;
        }
        if (docs.isEmpty()) {
            throw new VideoException(409, VideoException.KB_QIANFAN_DOCUMENT_REQUIRED,
                    "目标千帆知识库暂无文档，无法直接写入切片。请先在千帆平台向该知识库上传任意占位文档"
                            + "（8847 OpenAPI 未提供文档创建接口），或填写已有文档 ID 后重试");
        }
        if (docs.size() == 1 && response.totalCount() <= 1) {
            String onlyId = trimToNull(docs.get(0).id());
            if (onlyId != null) {
                return onlyId;
            }
        }
        String candidates = docs.stream()
                .map(DocumentView::id)
                .filter(id -> id != null && !id.isBlank())
                .limit(3)
                .collect(Collectors.joining("、"));
        throw new VideoException(409, VideoException.KB_QIANFAN_DOCUMENT_REQUIRED,
                "目标千帆知识库包含多个文档，请填写承载切片的 documentId 后重试（可选：" + candidates + "）");
    }

    private VideoException mapQianfanException(QianfanKnowledgeException e, String prefix) {
        String message = prefix + VideoModelClient.safeMessage(e);
        if (QianfanKnowledgeException.TIMEOUT.equals(e.code())) {
            return new VideoException(504, VideoException.KB_QIANFAN_SYNC_FAILED, message);
        }
        if (QianfanKnowledgeException.UNAVAILABLE.equals(e.code())) {
            return new VideoException(503, VideoException.KB_QIANFAN_UNCONFIGURED, message);
        }
        if (QianfanKnowledgeException.AUTH_FAILED.equals(e.code())
                || QianfanKnowledgeException.ERROR.equals(e.code())) {
            return new VideoException(502, VideoException.KB_QIANFAN_SYNC_FAILED, message);
        }
        return new VideoException(400, VideoException.KB_QIANFAN_INVALID, message);
    }

    private void synchronizeQianfanChunks(VideoStore.Asset asset, String knowledgebaseId, String documentId,
            String syncId, List<VideoStore.Chunk> chunks) {
        List<VideoStore.KbChunkMap> previous = store.listKbChunkMaps(asset.tenantId(), asset.assetId(),
                knowledgebaseId, documentId);
        for (VideoStore.KbChunkMap map : previous) {
            try {
                qianfanClient.deleteChunk(knowledgebaseId, map.qianfanChunkId());
            } catch (RuntimeException e) {
                throw new IllegalStateException("清理上一次同步切片失败（" + map.qianfanChunkId() + "）："
                        + VideoModelClient.safeMessage(e));
            }
            store.deleteKbChunkMap(asset.tenantId(), asset.assetId(), map.qianfanChunkId());
        }
        List<String> created = new ArrayList<>();
        try {
            for (VideoStore.Chunk chunk : chunks) {
                String content = buildQianfanChunkContent(asset, chunk);
                CreatedChunk createdChunk = qianfanClient.createChunk(knowledgebaseId, documentId, content);
                String qianfanChunkId = createdChunk == null || createdChunk.chunkId() == null
                        ? "" : createdChunk.chunkId().trim();
                if (qianfanChunkId.isEmpty()) {
                    throw new IllegalStateException("千帆新增切片未返回切片 ID");
                }
                created.add(qianfanChunkId);
                store.insertKbChunkMap(syncId, asset.tenantId(), asset.assetId(), knowledgebaseId, documentId,
                        chunk.chunkId(), qianfanChunkId);
            }
        } catch (RuntimeException e) {
            int rollbackFailed = 0;
            for (int i = created.size() - 1; i >= 0; i--) {
                String qianfanChunkId = created.get(i);
                try {
                    qianfanClient.deleteChunk(knowledgebaseId, qianfanChunkId);
                    store.deleteKbChunkMap(asset.tenantId(), asset.assetId(), qianfanChunkId);
                } catch (RuntimeException rollbackError) {
                    rollbackFailed++;
                    log.warn("rollback qianfan chunk {} failed: {}", qianfanChunkId,
                            rollbackError.getMessage());
                }
            }
            String message = VideoModelClient.safeMessage(e);
            if (rollbackFailed > 0) {
                message = message + "；回滚失败 " + rollbackFailed + " 条已创建切片，请检查千帆文档";
            }
            throw new IllegalStateException(message, e);
        }
    }

    String buildQianfanChunkContent(VideoStore.Asset asset, VideoStore.Chunk chunk) {
        String startTime = VideoMockLibrary.fmt(chunk.startMs());
        String endTime = VideoMockLibrary.fmt(chunk.endMs());
        StringBuilder sb = new StringBuilder();
        sb.append("【INLOE 视频知识】").append(asset.title() == null ? "" : asset.title()).append('\n');
        sb.append("视频ID：").append(asset.assetId())
                .append("｜切片ID：").append(chunk.chunkId())
                .append("｜切片类型：").append(chunk.kind())
                .append("｜时间段：").append(startTime).append('-').append(endTime)
                .append("｜起止毫秒：").append(chunk.startMs()).append('-').append(chunk.endMs());
        if (chunk.speaker() != null && !chunk.speaker().isBlank()) {
            sb.append("｜说话人：").append(chunk.speaker());
        }
        sb.append('\n');
        sb.append("切片标题：").append(chunk.title() == null ? "" : chunk.title()).append('\n');
        sb.append("内容：").append(chunk.text() == null ? "" : chunk.text());
        return sb.toString();
    }

    /** 人工确认结论后自动生成 EXPORT 同步包，失败只记录日志不影响确认动作。 */
    public Map<String, Object> autoAfterConfirm(VideoStore.Asset asset, String actorId, String actorName) {
        try {
            return create(asset, "EXPORT", null, null, "解析结论确认后自动生成", actorId, actorName, "SYSTEM");
        } catch (RuntimeException e) {
            log.warn("auto kb export after confirm failed for {}: {}", asset.assetId(), e.getMessage());
            return null;
        }
    }

    public String buildPackage(VideoStore.Asset asset, VideoStore.Analysis analysis,
            List<VideoStore.Chunk> chunks) {
        StringBuilder sb = new StringBuilder();
        List<String> tags = VideoJson.strList(asset.tagsJson());
        for (VideoStore.Chunk chunk : chunks) {
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("formatVersion", FORMAT_VERSION);
            line.put("source", "inloe-video");
            line.put("chunkId", chunk.chunkId());
            line.put("assetId", asset.assetId());
            line.put("videoId", asset.assetId());
            line.put("tenantId", asset.tenantId());
            line.put("projectId", asset.projectId());
            line.put("orgId", asset.orgId());
            line.put("videoTitle", asset.title());
            line.put("category", asset.category());
            line.put("classification", asset.classification());
            line.put("tags", tags);
            line.put("chunkKind", chunk.kind());
            line.put("title", chunk.title());
            line.put("content", chunk.text());
            line.put("startMs", chunk.startMs());
            line.put("endMs", chunk.endMs());
            line.put("startTime", VideoMockLibrary.fmt(chunk.startMs()));
            line.put("endTime", VideoMockLibrary.fmt(chunk.endMs()));
            line.put("speaker", chunk.speaker());
            line.put("keyframeSeq", chunk.keyframeSeq());
            line.put("keyframeTimeMs", chunk.keyframeTimeMs());
            line.put("transcriptSeq", chunk.transcriptSeq());
            line.put("modelVersion", chunk.modelVersion());
            line.put("manualRevision", chunk.manualRevision());
            line.put("analysisKind", analysis.kind());
            line.put("analysisStatus", analysis.status());
            line.put("videoSummary", analysis.summary());
            sb.append(VideoJson.write(line)).append('\n');
        }
        return sb.toString();
    }

    public Map<String, Object> summary(VideoStore.KbSync sync) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("syncId", sync.syncId());
        out.put("assetId", sync.assetId());
        out.put("mode", sync.mode());
        out.put("status", sync.status());
        out.put("format", sync.format());
        out.put("knowledgebaseId", sync.knowledgebaseId());
        out.put("documentId", sync.documentId());
        out.put("chunkCount", sync.chunkCount());
        out.put("packageKey", sync.packageKey());
        out.put("message", sync.message());
        out.put("createdBy", sync.createdBy());
        out.put("createdByName", sync.createdByName());
        out.put("createdAt", sync.createdAt());
        out.put("downloadUrl", "/api/videos/" + sync.assetId() + "/kb-sync/" + sync.syncId());
        return out;
    }

    private String storePackage(VideoStore.Asset asset, String syncId, String packageText) {
        ObjectStorageService storage = storageProvider.getIfAvailable();
        if (storage == null) {
            return null;
        }
        String key = asset.tenantId() + "/" + asset.projectId() + "/video/" + asset.assetId()
                + "/kb-sync/" + syncId + ".jsonl";
        try {
            storage.put(asset.tenantId(), asset.projectId(), key,
                    packageText.getBytes(StandardCharsets.UTF_8), "application/x-ndjson");
            return key;
        } catch (RuntimeException e) {
            log.warn("store kb sync package {} failed: {}", syncId, e.getMessage());
            return null;
        }
    }

    private void push(VideoStore.Asset asset, String knowledgebaseId, String documentId, String syncId,
            int chunkCount, String packageText) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("assetId", asset.assetId());
        body.put("syncId", syncId);
        body.put("title", asset.title());
        body.put("classification", asset.classification());
        body.put("knowledgebaseId", knowledgebaseId);
        body.put("documentId", documentId);
        body.put("format", "JSONL");
        body.put("chunkCount", chunkCount);
        body.put("filename", "video-" + asset.assetId() + "-" + syncId + ".jsonl");
        body.put("content", packageText);
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(props.kbSyncPushUrl()))
                    .timeout(Duration.ofSeconds(30))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(VideoJson.write(body), StandardCharsets.UTF_8));
            if (!props.kbSyncPushToken().isEmpty()) {
                builder.header("Authorization", "Bearer " + props.kbSyncPushToken());
            }
            HttpResponse<String> response = http.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new IllegalStateException("推送端点返回 HTTP " + response.statusCode());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("推送被中断");
        } catch (Exception e) {
            throw new IllegalStateException(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
    }

    private void audit(String tenantId, String actorId, String actorType, String assetId, String mode,
            String syncId, int chunkCount, String status, String kbId, String docId) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("assetId", assetId);
        detail.put("mode", mode);
        detail.put("syncId", syncId);
        detail.put("chunkCount", chunkCount);
        detail.put("status", status);
        if (kbId != null) {
            detail.put("knowledgebaseId", kbId);
        }
        if (docId != null) {
            detail.put("documentId", docId);
        }
        try {
            persistence.recordAudit(tenantId, actorId, actorType, "VIDEO_KB_SYNC", assetId, detail);
        } catch (RuntimeException e) {
            log.warn("audit VIDEO_KB_SYNC of {} failed: {}", assetId, e.getMessage());
        }
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
