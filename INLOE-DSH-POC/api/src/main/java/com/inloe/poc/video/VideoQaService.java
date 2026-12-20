package com.inloe.poc.video;

import com.inloe.poc.knowledge.QianfanKnowledgeDtos.KnowledgeChunk;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.QueryRequest;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.QueryResponse;
import com.inloe.poc.knowledge.QianfanKnowledgeProperties;
import com.inloe.poc.knowledge.QianfanKnowledgeService;
import com.inloe.poc.persistence.TaskPersistence;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 视频知识检索与问答：本地多模态检索（切片/转写/关键帧，带视频时间点）+ 千帆知识库 RAG 融合。
 * 回答优先使用平台默认模型（LLM），不可用或未启用时降级为带时间点引用的抽取式回答（EXTRACTIVE）；
 * 千帆知识库未配置或调用失败时以 qianfan.status=DEGRADED/NOT_CONFIGURED 标注，不阻断本地问答。
 */
@Service
public class VideoQaService {

    private static final Logger log = LoggerFactory.getLogger(VideoQaService.class);

    private final VideoStore store;
    private final VideoRetriever retriever;
    private final VideoModelClient modelClient;
    private final VideoProperties props;
    private final QianfanKnowledgeService qianfanService;
    private final QianfanKnowledgeProperties qianfanProps;
    private final TaskPersistence persistence;

    public VideoQaService(VideoStore store, VideoRetriever retriever, VideoModelClient modelClient,
            VideoProperties props, QianfanKnowledgeService qianfanService,
            QianfanKnowledgeProperties qianfanProps, TaskPersistence persistence) {
        this.store = store;
        this.retriever = retriever;
        this.modelClient = modelClient;
        this.props = props;
        this.qianfanService = qianfanService;
        this.qianfanProps = qianfanProps;
        this.persistence = persistence;
    }

    public Map<String, Object> ask(String tenantId, String actorId, String actorType, VideoStore.Asset asset,
            String query, Integer topK, Boolean useQianfan, List<String> knowledgebaseIds) {
        long started = System.currentTimeMillis();
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) {
            throw VideoException.badRequest(VideoException.QA_INVALID, "问题不能为空");
        }
        if (q.length() > 1024) {
            throw VideoException.badRequest(VideoException.QA_INVALID, "问题过长（最多 1024 字符）");
        }
        int k = topK == null ? 6 : Math.min(12, Math.max(1, topK));

        List<VideoStore.Chunk> chunks = store.listChunks(tenantId, asset.assetId());
        List<VideoStore.Segment> segments = store.listSegments(tenantId, asset.assetId());
        List<VideoStore.Keyframe> keyframes = store.listKeyframes(tenantId, asset.assetId());
        List<VideoRetriever.Match> local = retriever.search(q, chunks, segments, keyframes, k);

        String qianfanStatus;
        String qianfanError = null;
        List<Map<String, Object>> qianfanChunks = new ArrayList<>();
        if (useQianfan != null && !useQianfan) {
            qianfanStatus = "SKIPPED";
        } else if (!qianfanProps.transportConfigured()) {
            qianfanStatus = "NOT_CONFIGURED";
        } else {
            try {
                QueryRequest request = new QueryRequest(null, q, knowledgebaseIds, "hybrid",
                        Math.min(k, 6), 0, null, null, null, null, null, null);
                QueryResponse response = qianfanService.queryForTool(tenantId, "video-qa:" + asset.assetId(),
                        request);
                qianfanStatus = "OK";
                for (KnowledgeChunk chunk : response.chunks()) {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("kind", "qianfan");
                    item.put("id", chunk.chunkId());
                    item.put("title", chunk.documentName());
                    item.put("knowledgebaseId", chunk.knowledgebaseId());
                    item.put("documentId", chunk.documentId());
                    item.put("content", VideoJson.cut(chunk.content(), 400));
                    Double score = chunk.rankScore() != null ? chunk.rankScore() : chunk.retrievalScore();
                    item.put("score", score);
                    qianfanChunks.add(item);
                }
            } catch (RuntimeException e) {
                qianfanStatus = "DEGRADED";
                qianfanError = VideoModelClient.safeMessage(e);
            }
        }

        String answer = null;
        String generator = "EXTRACTIVE";
        String model = null;
        String providerId = null;
        if (props.llmEnabled() && !props.forceMock() && (!local.isEmpty() || !qianfanChunks.isEmpty())) {
            try {
                VideoModelClient.Result result = modelClient.complete(tenantId, qaSystemPrompt(),
                        qaUserPrompt(asset, q, local, qianfanChunks, k));
                answer = result.content().trim();
                generator = "LLM";
                model = result.model();
                providerId = result.providerId();
            } catch (RuntimeException e) {
                log.info("video qa llm unavailable, fallback to extractive: {}", e.getMessage());
                answer = null;
            }
        }
        if (answer == null || answer.isBlank()) {
            generator = "EXTRACTIVE";
            model = null;
            providerId = null;
            answer = extractiveAnswer(asset, local, qianfanChunks);
        }

        List<Map<String, Object>> citations = new ArrayList<>();
        List<Map<String, Object>> matches = new ArrayList<>();
        for (VideoRetriever.Match match : local) {
            citations.add(citation(match));
            matches.add(matchView(match));
        }
        for (Map<String, Object> item : qianfanChunks) {
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("kind", "qianfan");
            c.put("id", item.get("id"));
            c.put("title", item.get("title"));
            c.put("knowledgebaseId", item.get("knowledgebaseId"));
            c.put("documentId", item.get("documentId"));
            c.put("content", item.get("content"));
            c.put("score", item.get("score"));
            citations.add(c);
        }

        long tookMs = Math.max(0, System.currentTimeMillis() - started);
        Map<String, Object> qianfan = new LinkedHashMap<>();
        qianfan.put("status", qianfanStatus);
        qianfan.put("error", qianfanError);
        qianfan.put("chunks", qianfanChunks);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("assetId", asset.assetId());
        out.put("assetTitle", asset.title());
        out.put("query", q);
        out.put("answer", answer);
        out.put("generator", generator);
        out.put("model", model);
        out.put("providerId", providerId);
        out.put("citations", citations);
        out.put("matches", matches);
        out.put("qianfan", qianfan);
        out.put("tookMs", tookMs);

        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("queryLength", q.length());
        detail.put("topK", k);
        detail.put("localMatchCount", local.size());
        detail.put("qianfanStatus", qianfanStatus);
        detail.put("qianfanChunkCount", qianfanChunks.size());
        detail.put("generator", generator);
        detail.put("tookMs", tookMs);
        audit(tenantId, actorId, actorType, asset.assetId(), detail);
        return out;
    }

    /** 跨视频检索：在调用方给定的可见资产范围内做切片/转写/关键帧匹配，返回带视频时间点的命中。 */
    public Map<String, Object> search(List<VideoStore.Asset> assets, String query, int limit) {
        Map<String, Object> out = new LinkedHashMap<>();
        String q = query == null ? "" : query.trim();
        out.put("query", q);
        if (q.isEmpty() || assets == null || assets.isEmpty()) {
            out.put("total", 0);
            out.put("matches", List.of());
            return out;
        }
        String tenantId = assets.get(0).tenantId();
        Map<String, VideoStore.Asset> byId = new LinkedHashMap<>();
        List<String> assetIds = new ArrayList<>();
        for (VideoStore.Asset asset : assets) {
            if (byId.put(asset.assetId(), asset) == null) {
                assetIds.add(asset.assetId());
            }
        }
        List<VideoStore.Chunk> chunks = store.listChunksForAssets(tenantId, assetIds);
        List<VideoStore.Segment> segments = new ArrayList<>();
        List<VideoStore.Keyframe> keyframes = new ArrayList<>();
        int scanned = 0;
        for (String assetId : assetIds) {
            if (scanned++ >= 60) {
                break;
            }
            segments.addAll(store.listSegments(tenantId, assetId));
            keyframes.addAll(store.listKeyframes(tenantId, assetId));
        }
        List<VideoRetriever.Match> found = retriever.search(q, chunks, segments, keyframes, limit);
        List<Map<String, Object>> matches = new ArrayList<>();
        for (VideoRetriever.Match m : found) {
            VideoStore.Asset asset = byId.get(m.assetId());
            Map<String, Object> row = matchView(m);
            row.put("assetId", m.assetId());
            row.put("assetTitle", asset == null ? null : asset.title());
            row.put("assetCategory", asset == null ? null : asset.category());
            matches.add(row);
        }
        out.put("total", matches.size());
        out.put("matches", matches);
        return out;
    }

    private static String extractiveAnswer(VideoStore.Asset asset, List<VideoRetriever.Match> local,
            List<Map<String, Object>> qianfanChunks) {
        if (local.isEmpty() && qianfanChunks.isEmpty()) {
            return "未在视频《" + asset.title() + "》及相关知识库中检索到与该问题直接相关的证据。";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("根据视频《").append(asset.title()).append("》");
        if (!qianfanChunks.isEmpty()) {
            sb.append("及千帆知识库");
        }
        sb.append("检索到的相关证据：\n");
        int count = 0;
        for (VideoRetriever.Match m : local) {
            if (count >= 3) {
                break;
            }
            sb.append("- [").append(VideoMockLibrary.fmt(m.startMs())).append("] ")
                    .append(labelOf(m)).append("：")
                    .append(VideoJson.cut(m.quote() == null || m.quote().isBlank() ? m.text() : m.quote(), 160))
                    .append("\n");
            count++;
        }
        for (Map<String, Object> item : qianfanChunks) {
            if (count >= 5) {
                break;
            }
            sb.append("- [千帆知识库] ").append(item.get("title") == null ? "知识库文档" : item.get("title"))
                    .append("：").append(VideoJson.cut(String.valueOf(item.get("content")), 160)).append("\n");
            count++;
        }
        return sb.toString().strip();
    }

    private static String labelOf(VideoRetriever.Match m) {
        String title = m.title() == null || m.title().isBlank() ? "" : m.title();
        return switch (m.kind()) {
            case "chunk" -> "切片「" + title + "」";
            case "keyframe" -> "关键帧「" + title + "」";
            default -> m.speaker() == null || m.speaker().isBlank() ? "转写片段" : "转写 · " + m.speaker();
        };
    }

    static String qaSystemPrompt() {
        return "你是 INLOE 视频知识问答助手。只依据给定的视频证据与千帆知识库证据回答用户问题；"
                + "回答时用 [MM:SS] 标注对应视频时间点；证据不足时明确说明未检索到，不要编造。";
    }

    static String qaUserPrompt(VideoStore.Asset asset, String query, List<VideoRetriever.Match> local,
            List<Map<String, Object>> qianfanChunks, int topK) {
        StringBuilder sb = new StringBuilder();
        sb.append("用户问题：").append(query).append("\n\n");
        sb.append("视频标题：").append(asset.title()).append("\n[视频证据]\n");
        int count = 0;
        for (VideoRetriever.Match m : local) {
            if (count >= topK) {
                break;
            }
            sb.append("- [").append(VideoMockLibrary.fmt(m.startMs())).append("] (").append(m.kind()).append("/")
                    .append(m.title() == null ? "" : m.title()).append(") ")
                    .append(VideoJson.cut(m.text(), 400)).append("\n");
            count++;
        }
        if (local.isEmpty()) {
            sb.append("（无直接匹配的视频片段）\n");
        }
        if (!qianfanChunks.isEmpty()) {
            sb.append("\n[千帆知识库证据]\n");
            int c = 0;
            for (Map<String, Object> item : qianfanChunks) {
                if (c >= 4) {
                    break;
                }
                sb.append("- ").append(item.get("title") == null ? "知识库文档" : item.get("title")).append("：")
                        .append(VideoJson.cut(String.valueOf(item.get("content")), 400)).append("\n");
                c++;
            }
        }
        sb.append("\n请用中文简洁回答。");
        return sb.toString();
    }

    private static Map<String, Object> citation(VideoRetriever.Match m) {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("kind", m.kind());
        c.put("id", m.refId());
        c.put("title", m.title());
        c.put("quote", m.quote());
        c.put("startMs", m.startMs());
        c.put("endMs", m.endMs());
        c.put("startTime", VideoMockLibrary.fmt(m.startMs()));
        c.put("endTime", VideoMockLibrary.fmt(m.endMs()));
        c.put("speaker", m.speaker());
        c.put("keyframeSeq", m.keyframeSeq());
        c.put("keyframeTimeMs", m.keyframeTimeMs());
        c.put("score", round3(m.score()));
        return c;
    }

    private static Map<String, Object> matchView(VideoRetriever.Match m) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("kind", m.kind());
        row.put("id", m.refId());
        row.put("assetId", m.assetId());
        row.put("title", m.title());
        row.put("text", VideoJson.cut(m.text(), 300));
        row.put("quote", m.quote());
        row.put("startMs", m.startMs());
        row.put("endMs", m.endMs());
        row.put("startTime", VideoMockLibrary.fmt(m.startMs()));
        row.put("endTime", VideoMockLibrary.fmt(m.endMs()));
        row.put("speaker", m.speaker());
        row.put("keyframeSeq", m.keyframeSeq());
        row.put("keyframeTimeMs", m.keyframeTimeMs());
        row.put("score", round3(m.score()));
        return row;
    }

    private static double round3(double value) {
        return Math.round(value * 1000.0) / 1000.0;
    }

    private void audit(String tenantId, String actorId, String actorType, String assetId,
            Map<String, Object> detail) {
        try {
            persistence.recordAudit(tenantId, actorId, actorType, "VIDEO_QA", assetId, detail);
        } catch (RuntimeException e) {
            log.warn("audit VIDEO_QA of {} failed: {}", assetId, e.getMessage());
        }
    }
}
