package com.inloe.poc.video;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.StringUtils;

/**
 * 视频解析与多模态知识管理配置。
 * provider-mode：auto 优先真实 ffmpeg/ASR/OCR 并在不可用时降级；mock 直接使用确定性模拟数据；
 * http 强制走外部 ASR/OCR 端点（未配置则失败）。任何降级都会在结果中标注数据来源。
 */
@ConfigurationProperties(prefix = "inloe.video")
public record VideoProperties(
        boolean enabled,
        String providerMode,
        String ffmpegPath,
        String ffprobePath,
        String asrUrl,
        String ocrUrl,
        String providerToken,
        boolean llmEnabled,
        int llmTimeoutSeconds,
        int llmMaxTokens,
        boolean disableThinking,
        long maxVideoBytes,
        int maxDurationSeconds,
        int maxTranscriptSegments,
        int chunkMinChars,
        int chunkMaxChars,
        int maxChunks,
        int keyframeIntervalSeconds,
        int maxKeyframes,
        int workerThreads,
        int mockDurationSeconds,
        String kbSyncPushUrl,
        String kbSyncPushToken) {

    public VideoProperties {
        providerMode = StringUtils.hasText(providerMode) ? providerMode.trim().toLowerCase() : "auto";
        ffmpegPath = StringUtils.hasText(ffmpegPath) ? ffmpegPath.trim() : "ffmpeg";
        ffprobePath = StringUtils.hasText(ffprobePath) ? ffprobePath.trim() : "ffprobe";
        asrUrl = trim(asrUrl);
        ocrUrl = trim(ocrUrl);
        providerToken = trim(providerToken);
        llmTimeoutSeconds = llmTimeoutSeconds <= 0 ? 120 : llmTimeoutSeconds;
        llmMaxTokens = llmMaxTokens <= 0 ? 2048 : llmMaxTokens;
        maxVideoBytes = maxVideoBytes <= 0 ? 512L * 1024 * 1024 : maxVideoBytes;
        maxDurationSeconds = maxDurationSeconds <= 0 ? 7200 : maxDurationSeconds;
        maxTranscriptSegments = maxTranscriptSegments <= 0 ? 4000 : maxTranscriptSegments;
        chunkMinChars = chunkMinChars <= 0 ? 80 : chunkMinChars;
        chunkMaxChars = chunkMaxChars <= 0 ? 600 : chunkMaxChars;
        maxChunks = maxChunks <= 0 ? 400 : maxChunks;
        keyframeIntervalSeconds = keyframeIntervalSeconds <= 0 ? 30 : keyframeIntervalSeconds;
        maxKeyframes = maxKeyframes <= 0 ? 60 : maxKeyframes;
        workerThreads = workerThreads <= 0 ? 2 : workerThreads;
        mockDurationSeconds = mockDurationSeconds <= 0 ? 180 : mockDurationSeconds;
        kbSyncPushUrl = trim(kbSyncPushUrl);
        kbSyncPushToken = trim(kbSyncPushToken);
    }

    public static VideoProperties defaults() {
        return new VideoProperties(true, "auto", "ffmpeg", "ffprobe", "", "", "",
                true, 120, 2048, true, 512L * 1024 * 1024, 7200, 4000, 80, 600, 400,
                30, 60, 2, 180, "", "");
    }

    /** 是否强制模拟（mock）：不调用外部 ASR/OCR，也不做 ffmpeg 抽帧/探测。 */
    public boolean forceMock() {
        return "mock".equals(providerMode);
    }

    /** 是否允许使用 ffmpeg/ffprobe：mock 模式禁用；auto/http 尝试探测，不可用时降级。 */
    public boolean ffmpegAllowed() {
        return !forceMock();
    }

    public boolean asrConfigured() {
        return StringUtils.hasText(asrUrl);
    }

    public boolean ocrConfigured() {
        return StringUtils.hasText(ocrUrl);
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }
}
