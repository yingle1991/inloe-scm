package com.inloe.poc.video;

import com.inloe.poc.persistence.TaskPersistence;
import com.inloe.poc.storage.ObjectStorageClient;
import com.inloe.poc.storage.ObjectStorageService;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 视频解析异步管线：INGEST（探测）→ TRANSCODE（可选转码）→ TRANSCRIBE（字幕/ASR/降级）→
 * VISION（抽帧/OCR/降级）→ ANALYZE（平台模型/规则抽取）→ INDEX（混合切片）。
 * 每个阶段都记录降级原因与数据来源标签，失败时回写资产与作业错误码，不抛出到请求线程。
 */
@Component
public class VideoPipeline {

    private static final Logger log = LoggerFactory.getLogger(VideoPipeline.class);
    public static final String PROMPT_VERSION = "video-analyze/v1";
    private static final long MAX_SUBTITLE_BYTES = 2L * 1024 * 1024;

    private final VideoStore store;
    private final VideoProviders providers;
    private final VideoModelClient modelClient;
    private final VideoExtractiveAnalyzer analyzer;
    private final VideoChunker chunker;
    private final VideoProperties props;
    private final ObjectProvider<ObjectStorageService> storageProvider;
    private final TaskPersistence persistence;
    private final java.util.concurrent.Executor executor;
    private final Set<String> running = ConcurrentHashMap.newKeySet();

    public VideoPipeline(VideoStore store, VideoProviders providers, VideoModelClient modelClient,
            VideoExtractiveAnalyzer analyzer, VideoChunker chunker, VideoProperties props,
            ObjectProvider<ObjectStorageService> storageProvider, TaskPersistence persistence,
            @Qualifier("videoExecutor") java.util.concurrent.Executor executor) {
        this.store = store;
        this.providers = providers;
        this.modelClient = modelClient;
        this.analyzer = analyzer;
        this.chunker = chunker;
        this.props = props;
        this.storageProvider = storageProvider;
        this.persistence = persistence;
        this.executor = executor;
    }

    /** 提交后台解析；同一 jobId 去重，避免重复点击或恢复时并发执行。 */
    public void enqueue(String tenantId, String assetId, String jobId) {
        if (!running.add(jobId)) {
            return;
        }
        try {
            executor.execute(() -> {
                try {
                    runJob(tenantId, assetId, jobId);
                } finally {
                    running.remove(jobId);
                }
            });
        } catch (RuntimeException e) {
            running.remove(jobId);
            fail(tenantId, assetId, jobId, "INGEST", 0, VideoException.PROCESSING_FAILED,
                    "解析任务排队失败：" + VideoModelClient.safeMessage(e));
        }
    }

    /** 服务重启恢复：重新投递 QUEUED/RUNNING 的未完成作业。 */
    @EventListener(ApplicationReadyEvent.class)
    public void recover() {
        if (!props.enabled()) {
            return;
        }
        List<VideoStore.Job> jobs;
        try {
            jobs = store.listRecoverableJobs(50);
        } catch (RuntimeException e) {
            log.warn("video job recovery skipped: {}", e.getMessage());
            return;
        }
        for (VideoStore.Job job : jobs) {
            if (store.findAsset(job.tenantId(), job.assetId()).isEmpty()) {
                fail(job.tenantId(), job.assetId(), job.jobId(), job.stage(), job.progress(),
                        VideoException.PROCESSING_FAILED, "视频资产不存在");
                continue;
            }
            enqueue(job.tenantId(), job.assetId(), job.jobId());
        }
    }

    void runJob(String tenantId, String assetId, String jobId) {
        Optional<VideoStore.Asset> found = store.findAsset(tenantId, assetId);
        if (found.isEmpty()) {
            fail(tenantId, assetId, jobId, "INGEST", 0, VideoException.PROCESSING_FAILED, "视频资产不存在");
            return;
        }
        VideoStore.Asset asset = found.get();
        List<String> notes = new ArrayList<>();
        String stage = "INGEST";
        int progress = 5;
        Path dir = null;
        try {
            store.updateAssetStatus(tenantId, assetId, "PROCESSING", null, null);
            store.updateJob(jobId, "INGEST", "RUNNING", progress, "下载并探测视频元数据");

            ObjectStorageService storage = storageProvider.getIfAvailable();
            if (storage == null) {
                throw VideoException.storageUnavailable("对象存储未启用（inloe.object-storage.enabled=false）");
            }
            dir = Files.createTempDirectory("inloe-video-");

            // ---------------------------------------------------------- INGEST
            Path source = download(storage, asset, dir);
            VideoProviders.MediaInfo media = providers.probe(source);
            if (media.durationSeconds() != null && media.durationSeconds() > props.maxDurationSeconds()) {
                throw VideoException.failed(VideoException.PROCESSING_FAILED,
                        "视频时长 " + media.durationSeconds() + " 秒超过上限 " + props.maxDurationSeconds() + " 秒");
            }
            if (media.error() != null && !media.error().isBlank()) {
                notes.add("媒体探测降级：" + media.error());
            }
            int duration = media.durationSeconds() != null && media.durationSeconds() > 0
                    ? media.durationSeconds() : props.mockDurationSeconds();
            store.updateAssetMedia(tenantId, assetId, duration,
                    media.durationSeconds() != null ? media.width() : null,
                    media.durationSeconds() != null ? media.height() : null);

            // ------------------------------------------------------- TRANSCODE
            stage = "TRANSCODE";
            progress = 22;
            store.updateJob(jobId, stage, "RUNNING", progress, "格式检查与规范化");
            Path playable = source;
            String ext = extensionOf(asset.filename());
            boolean needsTranscode = !Set.of("mp4", "webm").contains(ext);
            if (providers.ffmpegAvailable() && needsTranscode) {
                store.updateJob(jobId, stage, "RUNNING", 28, "转码为 MP4（H.264/AAC）");
                Path normalized = dir.resolve("normalized.mp4");
                if (providers.transcodeToMp4(source, normalized)) {
                    String key = asset.tenantId() + "/" + asset.projectId() + "/video/" + assetId
                            + "/normalized.mp4";
                    try {
                        storage.put(tenantId, asset.projectId(), key, Files.readAllBytes(normalized), "video/mp4");
                        store.updateAssetStorage(tenantId, assetId, key, "video/mp4");
                        playable = normalized;
                        notes.add("已转码为 MP4 便于在线播放");
                    } catch (RuntimeException e) {
                        notes.add("转码结果上传失败，保留原文件：" + VideoModelClient.safeMessage(e));
                    }
                } else {
                    notes.add("ffmpeg 转码失败，保留原文件");
                }
            } else if (needsTranscode && !providers.ffmpegAvailable()) {
                notes.add("ffmpeg 不可用，跳过转码");
            }

            // ------------------------------------------------------ TRANSCRIBE
            stage = "TRANSCRIBE";
            progress = 40;
            store.updateJob(jobId, stage, "RUNNING", progress, "语音转写与说话人分离");
            List<VideoStore.SegmentDraft> segments = transcribe(storage, asset, duration, notes);

            // ---------------------------------------------------------- VISION
            stage = "VISION";
            progress = 62;
            store.updateJob(jobId, stage, "RUNNING", progress, "关键帧抽取与画面理解");
            List<VideoStore.KeyframeDraft> keyframes = vision(storage, asset, playable, segments, duration, notes);

            // --------------------------------------------------------- ANALYZE
            stage = "ANALYZE";
            progress = 76;
            store.updateJob(jobId, stage, "RUNNING", progress, "智能解析会议/培训要点");
            VideoStore.AnalysisDraft draft = analyze(asset, segments, keyframes, duration, notes);
            store.saveAnalysis(tenantId, assetId, draft, true);

            // ----------------------------------------------------------- INDEX
            stage = "INDEX";
            progress = 92;
            store.updateJob(jobId, stage, "RUNNING", progress, "混合切片与知识索引");
            List<Map<String, Object>> chapters = VideoJson.list(draft.chaptersJson());
            String modelVersion = draft.generator()
                    + (draft.model() != null && !draft.model().isBlank() ? ":" + draft.model() : "");
            List<VideoStore.ChunkDraft> chunks = chunker.chunk(segments, keyframes, chapters,
                    modelVersion, 0, props);
            store.replaceChunks(tenantId, assetId, asset.orgId(), chunks);

            StringBuilder message = new StringBuilder();
            message.append("解析完成：").append(segments.size()).append(" 段转写，")
                    .append(keyframes.size()).append(" 个关键帧，").append(chunks.size()).append(" 个知识切片");
            if (!notes.isEmpty()) {
                message.append("；").append(String.join("；", notes));
            }
            store.finishJob(jobId, "DONE", "SUCCEEDED", 100, message.toString(), null, null);
            store.updateAssetStatus(tenantId, assetId, "READY", null, null);

            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("jobId", jobId);
            detail.put("segments", segments.size());
            detail.put("keyframes", keyframes.size());
            detail.put("chunks", chunks.size());
            detail.put("generator", draft.generator());
            detail.put("model", draft.model());
            audit(tenantId, assetId, "VIDEO_PROCESS_COMPLETED", detail);
        } catch (Exception e) {
            String code = e instanceof VideoException ve ? ve.code() : VideoException.PROCESSING_FAILED;
            String message = VideoModelClient.safeMessage(e);
            if (message == null || message.isBlank()) {
                message = e.getClass().getSimpleName();
            }
            fail(tenantId, assetId, jobId, stage, progress, code, message);
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("jobId", jobId);
            detail.put("code", code);
            detail.put("stage", stage);
            audit(tenantId, assetId, "VIDEO_PROCESS_FAILED", detail);
        } finally {
            if (dir != null) {
                deleteRecursively(dir);
            }
        }
    }

    // -------------------------------------------------------------- transcribe

    private List<VideoStore.SegmentDraft> transcribe(ObjectStorageService storage, VideoStore.Asset asset,
            int duration, List<String> notes) {
        List<VideoStore.SegmentDraft> segments = null;
        if (asset.subtitleKey() != null && !asset.subtitleKey().isBlank()) {
            try {
                byte[] bytes = storage.readAll(asset.tenantId(), asset.projectId(), asset.subtitleKey(),
                        MAX_SUBTITLE_BYTES);
                String content = new String(bytes, StandardCharsets.UTF_8);
                List<VideoSubtitleParser.ParsedSegment> parsed = VideoSubtitleParser.parse(content,
                        asset.subtitleFilename());
                segments = toDrafts(parsed, duration);
                if (!segments.isEmpty()) {
                    notes.add("转写来源：旁路字幕「"
                            + (asset.subtitleFilename() == null ? "subtitle" : asset.subtitleFilename()) + "」");
                }
            } catch (RuntimeException e) {
                notes.add("旁路字幕读取/解析失败：" + VideoModelClient.safeMessage(e));
                segments = null;
            }
        }
        if (segments == null || segments.isEmpty()) {
            if (props.forceMock()) {
                segments = VideoMockLibrary.segments(asset.title(), asset.category(), duration);
                notes.add("mock 模式使用确定性模拟转写（MOCK）");
            } else if (props.asrConfigured()) {
                try {
                    ObjectStorageClient.PresignedUrl url = storage.presignGetInternal(asset.tenantId(), asset.projectId(),
                            asset.storageKey());
                    List<VideoProviders.AsrSegment> asr = providers.asr(asset.assetId(), asset.filename(),
                            url.url(), duration, asset.language());
                    List<VideoStore.SegmentDraft> drafts = new ArrayList<>();
                    for (VideoProviders.AsrSegment item : asr) {
                        drafts.add(new VideoStore.SegmentDraft(item.startMs(), item.endMs(), item.speaker(),
                                item.text(), "ASR"));
                    }
                    segments = limitSegments(drafts);
                    notes.add("转写来源：ASR 服务");
                } catch (RuntimeException e) {
                    throw new VideoException(502, VideoException.PROCESSING_FAILED,
                            "ASR 调用失败，无法读取真实转写：" + VideoModelClient.safeMessage(e));
                }
            } else {
                throw new VideoException(502, VideoException.PROCESSING_FAILED,
                        "未配置 ASR 且无旁路字幕，无法读取真实转写（INLOE_VIDEO_ASR_URL）");
            }
        }
        store.replaceSegments(asset.tenantId(), asset.assetId(), segments);
        return segments;
    }

    private List<VideoStore.SegmentDraft> toDrafts(List<VideoSubtitleParser.ParsedSegment> parsed, int duration) {
        if (parsed == null || parsed.isEmpty()) {
            return List.of();
        }
        List<VideoStore.SegmentDraft> out = new ArrayList<>();
        boolean untimed = parsed.get(0).startMs() < 0;
        if (untimed) {
            int totalMs = Math.max(1000, duration * 1000);
            int count = parsed.size();
            for (int i = 0; i < count; i++) {
                VideoSubtitleParser.ParsedSegment p = parsed.get(i);
                int start = (int) ((long) i * totalMs / count);
                int end = (int) ((long) (i + 1) * totalMs / count);
                out.add(new VideoStore.SegmentDraft(start, Math.max(start + 300, end), p.speaker(), p.text(),
                        "SIDECAR"));
            }
        } else {
            for (VideoSubtitleParser.ParsedSegment p : parsed) {
                int start = Math.max(0, p.startMs());
                int end = Math.max(start + 300, p.endMs());
                out.add(new VideoStore.SegmentDraft(start, end, p.speaker(), p.text(), "SIDECAR"));
            }
        }
        return limitSegments(out);
    }

    private List<VideoStore.SegmentDraft> limitSegments(List<VideoStore.SegmentDraft> drafts) {
        int limit = props.maxTranscriptSegments();
        return drafts.size() > limit ? new ArrayList<>(drafts.subList(0, limit)) : drafts;
    }

    // ------------------------------------------------------------------ vision

    private List<VideoStore.KeyframeDraft> vision(ObjectStorageService storage, VideoStore.Asset asset,
            Path playable, List<VideoStore.SegmentDraft> segments, int duration, List<String> notes) {
        int interval = props.keyframeIntervalSeconds();
        List<VideoStore.KeyframeDraft> keyframes = new ArrayList<>();
        boolean extracted = false;
        if (providers.ffmpegAvailable()) {
            Path framesDir;
            try {
                framesDir = Files.createTempDirectory("inloe-video-frames-");
            } catch (IOException e) {
                framesDir = null;
            }
            List<Path> files = framesDir == null ? List.of()
                    : providers.extractFrames(playable, framesDir, interval, props.maxKeyframes());
            try {
                if (!files.isEmpty()) {
                    List<VideoProviders.OcrFrame> ocrFrames = new ArrayList<>();
                    for (int i = 0; i < files.size(); i++) {
                        Path file = files.get(i);
                        int timeMs = i * interval * 1000;
                        String key = asset.tenantId() + "/" + asset.projectId() + "/video/" + asset.assetId()
                                + "/keyframes/" + (i + 1) + ".jpg";
                        String storedKey = key;
                        try {
                            storage.put(asset.tenantId(), asset.projectId(), key, Files.readAllBytes(file),
                                    "image/jpeg");
                        } catch (Exception e) {
                            storedKey = null;
                            notes.add("关键帧图片上传失败（第 " + (i + 1) + " 帧）："
                                    + VideoModelClient.safeMessage(e));
                        }
                        String excerpt = VideoMockLibrary.nearestText(segments, timeMs, 48);
                        keyframes.add(new VideoStore.KeyframeDraft(timeMs, storedKey, null,
                                excerpt.isEmpty() ? "关键帧画面" : "画面转写上下文：" + excerpt, "画面截图", "FFMPEG"));
                        if (storedKey != null) {
                            try {
                                String url = storage.presignGetInternal(asset.tenantId(), asset.projectId(), storedKey)
                                        .url();
                                ocrFrames.add(new VideoProviders.OcrFrame(i, timeMs, url));
                            } catch (RuntimeException ignored) {
                                // 预签名失败时跳过 OCR 输入
                            }
                        }
                    }
                    extracted = true;
                    notes.add("关键帧来源：ffmpeg 抽帧（" + files.size() + " 帧）");
                    if (!props.forceMock() && props.ocrConfigured() && !ocrFrames.isEmpty()) {
                        try {
                            List<VideoProviders.OcrResult> results = providers.ocr(asset.assetId(), ocrFrames);
                            Map<Integer, VideoProviders.OcrResult> bySeq = new HashMap<>();
                            for (VideoProviders.OcrResult r : results) {
                                bySeq.put(r.seq(), r);
                            }
                            List<VideoStore.KeyframeDraft> merged = new ArrayList<>();
                            for (int i = 0; i < keyframes.size(); i++) {
                                VideoStore.KeyframeDraft k = keyframes.get(i);
                                VideoProviders.OcrResult r = bySeq.get(i);
                                if (r == null) {
                                    merged.add(k);
                                    continue;
                                }
                                merged.add(new VideoStore.KeyframeDraft(k.timeMs(), k.imageKey(),
                                        r.ocrText() != null ? r.ocrText() : k.ocrText(),
                                        r.caption() != null ? r.caption() : k.caption(),
                                        r.sceneLabel() != null ? r.sceneLabel() : k.sceneLabel(),
                                        r.source()));
                            }
                            keyframes = merged;
                            String providerLabel = results.stream().map(VideoProviders.OcrResult::source)
                                    .filter(s -> s != null && !s.isBlank()).distinct()
                                    .reduce((a, b) -> a + "/" + b).orElse("OCR/VLM");
                            notes.add("画面理解来源：" + providerLabel + " 服务");
                        } catch (RuntimeException e) {
                            if ("http".equals(props.providerMode())) {
                                throw new VideoException(502, VideoException.PROCESSING_FAILED,
                                        "OCR 调用失败：" + VideoModelClient.safeMessage(e));
                            }
                            notes.add("OCR/VLM 调用失败，保留抽帧与转写上下文："
                                    + VideoModelClient.safeMessage(e));
                        }
                    }
                } else if (!providers.ffmpegAvailable()) {
                    notes.add("ffmpeg 不可用，关键帧降级为模拟数据");
                }
            } finally {
                if (framesDir != null) {
                    deleteRecursively(framesDir);
                }
            }
        }
        if (!extracted) {
            if (props.forceMock()) {
                keyframes = new ArrayList<>(VideoMockLibrary.keyframes(asset.title(), asset.category(), duration,
                        segments, interval, props.maxKeyframes()));
                notes.add("mock 模式使用确定性模拟关键帧（MOCK）");
            } else {
                throw new VideoException(502, VideoException.PROCESSING_FAILED,
                        "ffmpeg 抽帧失败，无法读取真实画面");
            }
        }
        store.replaceKeyframes(asset.tenantId(), asset.assetId(), keyframes);
        return keyframes;
    }

    // ----------------------------------------------------------------- analyze

    private VideoStore.AnalysisDraft analyze(VideoStore.Asset asset, List<VideoStore.SegmentDraft> segments,
            List<VideoStore.KeyframeDraft> keyframes, int duration, List<String> notes) {
        if (props.llmEnabled() && !props.forceMock()) {
            try {
                VideoModelClient.Result result = modelClient.complete(asset.tenantId(), analyzeSystemPrompt(),
                        analyzeUserPrompt(asset, segments, keyframes, duration));
                Map<String, Object> root = VideoJson.object(VideoJson.extractJsonObject(result.content()));
                if (root == null) {
                    throw new IllegalStateException("模型输出不是合法 JSON 对象");
                }
                VideoStore.AnalysisDraft draft = fromLlm(root, asset, result);
                notes.add("解析生成：LLM（" + result.model() + "）");
                return draft;
            } catch (RuntimeException e) {
                if ("http".equals(props.providerMode())) {
                    throw new VideoException(502, VideoException.PROCESSING_FAILED,
                            "LLM 解析失败：" + VideoModelClient.safeMessage(e));
                }
                notes.add("LLM 解析降级为规则抽取：" + VideoModelClient.safeMessage(e));
            }
        } else {
            notes.add("未启用平台默认模型，使用规则抽取解析（EXTRACTIVE）");
        }
        VideoStore.AnalysisDraft draft = analyzer.analyze(asset.title(), asset.category(), segments, keyframes,
                duration);
        notes.add("解析生成：确定性规则抽取（EXTRACTIVE）");
        return draft;
    }

    static String analyzeSystemPrompt() {
        return "你是 INLOE 企业视频智能解析引擎，把视频转写与关键帧理解结果整理成结构化知识。"
                + "严格输出单个 JSON 对象，不要输出任何解释、Markdown 或代码围栏。字段："
                + "kind（MEETING|TRAINING|GENERAL）、summary（300 字内）、"
                + "topics[{title,summary,startMs}]、chapters[{title,summary,startMs,endMs}]、"
                + "knowledgePoints[{title,detail,startMs}]、actions[{item,owner,dueDate,startMs,endMs}]、"
                + "decisions[{decision,startMs,endMs}]、keyClips[{title,startMs,endMs,reason}]、"
                + "quiz[{question,options:[四个选项，分别以 A. B. C. D. 开头],answer,explanation,startMs}]。"
                + "会议类视频重点抽取决议与行动项（负责人、完成时限）；培训类视频重点抽取章节、知识点与测验题"
                + "（answer 为选项字母）；所有 startMs/endMs 为毫秒整数；不确定的负责人/时限填 null。";
    }

    static String analyzeUserPrompt(VideoStore.Asset asset, List<VideoStore.SegmentDraft> segments,
            List<VideoStore.KeyframeDraft> keyframes, int duration) {
        String cat = VideoMockLibrary.normalizeCategory(asset.category());
        StringBuilder sb = new StringBuilder();
        sb.append("视频标题：").append(asset.title()).append("\n");
        sb.append("业务分类：").append(cat).append("\n");
        sb.append("时长（秒）：").append(duration).append("\n\n[带时间戳转写]\n");
        int count = 0;
        int chars = 0;
        for (VideoStore.SegmentDraft seg : segments) {
            if (count >= 240 || chars > 14000) {
                sb.append("...（转写过长已截断）\n");
                break;
            }
            String line = "[" + VideoMockLibrary.fmt(seg.startMs()) + " - " + VideoMockLibrary.fmt(seg.endMs())
                    + "] " + (seg.speaker() == null || seg.speaker().isBlank() ? "" : seg.speaker() + "：")
                    + seg.text() + "\n";
            sb.append(line);
            chars += line.length();
            count++;
        }
        sb.append("\n[关键帧画面信息]\n");
        int frameCount = 0;
        for (VideoStore.KeyframeDraft k : keyframes) {
            if (frameCount >= 30) {
                break;
            }
            sb.append("[").append(VideoMockLibrary.fmt(k.timeMs())).append("] ")
                    .append(k.sceneLabel() == null ? "" : k.sceneLabel() + "｜")
                    .append(k.ocrText() == null ? "" : k.ocrText() + "｜")
                    .append(k.caption() == null ? "" : k.caption()).append("\n");
            frameCount++;
        }
        sb.append("\n请输出 JSON 对象。");
        return sb.toString();
    }

    static VideoStore.AnalysisDraft fromLlm(Map<String, Object> root, VideoStore.Asset asset,
            VideoModelClient.Result result) {
        String summary = VideoJson.cut(VideoJson.str(root, "summary"), 800);
        List<Map<String, Object>> chapters = normalizeItems(root.get("chapters"), "chapter");
        List<Map<String, Object>> topics = normalizeItems(root.get("topics"), "topic");
        List<Map<String, Object>> decisions = normalizeItems(root.get("decisions"), "decision");
        List<Map<String, Object>> actions = normalizeItems(root.get("actions"), "action");
        List<Map<String, Object>> knowledgePoints = normalizeItems(root.get("knowledgePoints"), "knowledge");
        List<Map<String, Object>> keyClips = normalizeItems(root.get("keyClips"), "clip");
        List<Map<String, Object>> quiz = normalizeItems(root.get("quiz"), "quiz");
        if ((summary == null || summary.isBlank()) && chapters.isEmpty() && topics.isEmpty()) {
            throw new IllegalStateException("模型输出缺少 summary/chapters/topics");
        }
        if (topics.isEmpty() && !chapters.isEmpty()) {
            for (Map<String, Object> ch : chapters) {
                Map<String, Object> topic = new LinkedHashMap<>();
                topic.put("title", ch.get("title"));
                topic.put("summary", ch.get("summary"));
                topic.put("startMs", ch.get("startMs"));
                topics.add(topic);
            }
        }
        if (chapters.isEmpty() && !topics.isEmpty()) {
            for (int i = 0; i < topics.size(); i++) {
                Map<String, Object> t = topics.get(i);
                int start = toInt(t.get("startMs"), 0);
                int end = i + 1 < topics.size() ? toInt(topics.get(i + 1).get("startMs"), start + 30_000)
                        : start + 30_000;
                Map<String, Object> ch = new LinkedHashMap<>();
                ch.put("title", t.get("title"));
                ch.put("summary", t.get("summary"));
                ch.put("startMs", start);
                ch.put("endMs", Math.max(start + 1000, end));
                chapters.add(ch);
            }
        }
        String kind = String.valueOf(root.getOrDefault("kind", "")).trim().toUpperCase(Locale.ROOT);
        if (!Set.of("MEETING", "TRAINING", "GENERAL").contains(kind)) {
            String cat = VideoMockLibrary.normalizeCategory(asset.category());
            kind = "meeting".equals(cat) ? "MEETING" : "training".equals(cat) ? "TRAINING" : "GENERAL";
        }
        return new VideoStore.AnalysisDraft(kind, summary == null ? "" : summary,
                VideoJson.write(topics), VideoJson.write(chapters), VideoJson.write(knowledgePoints),
                VideoJson.write(actions), VideoJson.write(decisions), VideoJson.write(keyClips),
                VideoJson.write(quiz), "LLM", result.providerId(), result.model(), PROMPT_VERSION);
    }

    private static List<Map<String, Object>> normalizeItems(Object raw, String type) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (!(raw instanceof List<?> list)) {
            return out;
        }
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> map)) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            switch (type) {
                case "chapter" -> {
                    String title = VideoJson.cut(str(map, "title"), 80);
                    String summary = VideoJson.cut(str(map, "summary"), 300);
                    if (title == null && summary == null) {
                        continue;
                    }
                    int start = Math.max(0, toInt(map.get("startMs"), 0));
                    row.put("title", title == null ? "章节" : title);
                    row.put("summary", summary == null ? "" : summary);
                    row.put("startMs", start);
                    row.put("endMs", Math.max(start + 1000, toInt(map.get("endMs"), start + 30_000)));
                }
                case "topic" -> {
                    String title = VideoJson.cut(str(map, "title"), 80);
                    if (title == null) {
                        continue;
                    }
                    row.put("title", title);
                    row.put("summary", VideoJson.cut(str(map, "summary"), 300));
                    row.put("startMs", Math.max(0, toInt(map.get("startMs"), 0)));
                }
                case "knowledge" -> {
                    String title = VideoJson.cut(str(map, "title"), 80);
                    String detail = VideoJson.cut(firstStr(map, "detail", "summary"), 600);
                    if (title == null && detail == null) {
                        continue;
                    }
                    row.put("title", title == null ? VideoJson.cut(detail, 24) : title);
                    row.put("detail", detail == null ? "" : detail);
                    row.put("startMs", Math.max(0, toInt(map.get("startMs"), 0)));
                }
                case "action" -> {
                    String itemText = VideoJson.cut(firstStr(map, "item", "text", "title"), 300);
                    if (itemText == null) {
                        continue;
                    }
                    row.put("item", itemText);
                    row.put("owner", VideoJson.cut(str(map, "owner"), 40));
                    row.put("dueDate", VideoJson.cut(str(map, "dueDate"), 40));
                    int start = Math.max(0, toInt(map.get("startMs"), 0));
                    row.put("startMs", start);
                    row.put("endMs", Math.max(start, toInt(map.get("endMs"), start + 2000)));
                }
                case "decision" -> {
                    String decision = VideoJson.cut(firstStr(map, "decision", "text", "title"), 400);
                    if (decision == null) {
                        continue;
                    }
                    int start = Math.max(0, toInt(map.get("startMs"), 0));
                    row.put("decision", decision);
                    row.put("startMs", start);
                    row.put("endMs", Math.max(start, toInt(map.get("endMs"), start + 2000)));
                }
                case "clip" -> {
                    String title = VideoJson.cut(str(map, "title"), 80);
                    if (title == null) {
                        continue;
                    }
                    int start = Math.max(0, toInt(map.get("startMs"), 0));
                    int end = toInt(map.get("endMs"), start + 30_000);
                    row.put("title", title);
                    row.put("startMs", start);
                    row.put("endMs", Math.max(start + 1000, end));
                    row.put("reason", VideoJson.cut(str(map, "reason"), 120));
                }
                case "quiz" -> {
                    String question = VideoJson.cut(str(map, "question"), 300);
                    if (question == null) {
                        continue;
                    }
                    List<String> options = new ArrayList<>();
                    if (map.get("options") instanceof List<?> rawOptions) {
                        for (Object opt : rawOptions) {
                            if (opt != null) {
                                options.add(VideoJson.cut(String.valueOf(opt), 160));
                            }
                        }
                    }
                    if (options.size() < 2) {
                        continue;
                    }
                    Object answerRaw = map.get("answer");
                    String answer = (answerRaw == null ? "A" : String.valueOf(answerRaw)).trim().toUpperCase(Locale.ROOT);
                    row.put("question", question);
                    row.put("options", options);
                    row.put("answer", answer.length() > 1 ? answer.substring(0, 1) : answer);
                    row.put("explanation", VideoJson.cut(str(map, "explanation"), 400));
                    row.put("startMs", Math.max(0, toInt(map.get("startMs"), 0)));
                }
                default -> {
                    continue;
                }
            }
            out.add(row);
            if (out.size() >= 40) {
                break;
            }
        }
        return out;
    }

    private static String str(Map<?, ?> map, String key) {
        Object value = map.get(key);
        if (value == null) {
            return null;
        }
        String s = String.valueOf(value).trim();
        return s.isEmpty() || "null".equalsIgnoreCase(s) ? null : s;
    }

    private static String firstStr(Map<?, ?> map, String... keys) {
        for (String key : keys) {
            String value = str(map, key);
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private static int toInt(Object value, int def) {
        if (value instanceof Number n) {
            return n.intValue();
        }
        if (value instanceof String s && !s.isBlank()) {
            try {
                return (int) Math.round(Double.parseDouble(s.trim()));
            } catch (NumberFormatException ignored) {
                return def;
            }
        }
        return def;
    }

    // ---------------------------------------------------------------- helpers

    private Path download(ObjectStorageService storage, VideoStore.Asset asset, Path dir) throws IOException {
        String ext = extensionOf(asset.filename());
        Path target = dir.resolve("source" + (ext.isEmpty() ? ".bin" : "." + ext));
        long total = 0;
        try (InputStream in = storage.open(asset.tenantId(), asset.projectId(), asset.storageKey());
                OutputStream out = Files.newOutputStream(target)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) >= 0) {
                total += read;
                if (total > props.maxVideoBytes()) {
                    throw VideoException.badRequest(VideoException.TOO_LARGE,
                            "视频文件大小超过处理上限 " + props.maxVideoBytes() + " 字节");
                }
                out.write(buffer, 0, read);
            }
        }
        if (total <= 0) {
            throw VideoException.failed(VideoException.PROCESSING_FAILED, "视频文件为空");
        }
        return target;
    }

    static String extensionOf(String filename) {
        if (filename == null) {
            return "";
        }
        int idx = filename.lastIndexOf('.');
        if (idx < 0 || idx == filename.length() - 1) {
            return "";
        }
        return filename.substring(idx + 1).toLowerCase(Locale.ROOT);
    }

    private void fail(String tenantId, String assetId, String jobId, String stage, int progress, String code,
            String message) {
        try {
            String safe = VideoStore.cut(message, 480);
            store.finishJob(jobId, stage, "FAILED", progress, "解析失败：" + safe, code, safe);
            store.updateAssetStatus(tenantId, assetId, "FAILED", code, safe);
        } catch (RuntimeException e) {
            log.warn("record video job failure {} failed: {}", jobId, e.getMessage());
        }
    }

    private void audit(String tenantId, String assetId, String action, Map<String, Object> detail) {
        try {
            persistence.recordAudit(tenantId, "system", "SYSTEM", action, assetId, detail);
        } catch (RuntimeException e) {
            log.warn("audit {} of {} failed: {}", action, assetId, e.getMessage());
        }
    }

    private static void deleteRecursively(Path dir) {
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // 临时文件清理失败不影响解析结果
                }
            });
        } catch (IOException ignored) {
            // 目录不存在或已清理
        }
    }
}
