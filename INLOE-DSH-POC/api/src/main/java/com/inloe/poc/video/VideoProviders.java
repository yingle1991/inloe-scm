package com.inloe.poc.video;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.springframework.stereotype.Component;

/**
 * 外部能力适配层：ffprobe/ffmpeg 探测、转码、音频分离、抽帧，以及可选 HTTP ASR/OCR 端点。
 * 所有调用都可失败并由管线降级；端点与令牌只从配置/环境变量读取，不写日志。
 */
@Component
public class VideoProviders {

    public record MediaInfo(Integer durationSeconds, Integer width, Integer height, String formatName,
            boolean hasVideo, boolean hasAudio, String error) {
        public static MediaInfo unknown(String error) {
            return new MediaInfo(null, null, null, null, true, false, error);
        }
    }

    public record AsrSegment(int startMs, int endMs, String speaker, String text) {
    }

    public record OcrFrame(int seq, int timeMs, String imageUrl) {
    }

    public record OcrResult(int seq, String ocrText, String caption, String sceneLabel, String source) {
    }

    private record Proc(int exit, String output) {
    }

    private final VideoProperties props;
    private final HttpClient http;
    private volatile Boolean ffprobeReady;
    private volatile Boolean ffmpegReady;

    public VideoProviders(VideoProperties props) {
        this.props = props;
        this.http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(5)).build();
    }

    // ------------------------------------------------------------- ffmpeg / ffprobe

    public boolean ffprobeAvailable() {
        if (!props.ffmpegAllowed()) {
            return false;
        }
        Boolean cached = ffprobeReady;
        if (cached != null) {
            return cached;
        }
        synchronized (this) {
            if (ffprobeReady == null) {
                ffprobeReady = canRun(List.of(props.ffprobePath(), "-version"));
            }
            return ffprobeReady;
        }
    }

    public boolean ffmpegAvailable() {
        if (!props.ffmpegAllowed()) {
            return false;
        }
        Boolean cached = ffmpegReady;
        if (cached != null) {
            return cached;
        }
        synchronized (this) {
            if (ffmpegReady == null) {
                ffmpegReady = canRun(List.of(props.ffmpegPath(), "-version"));
            }
            return ffmpegReady;
        }
    }

    private boolean canRun(List<String> command) {
        try {
            Proc proc = runProcess(command, 4);
            return proc.exit() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    public MediaInfo probe(Path file) {
        if (!ffprobeAvailable()) {
            return MediaInfo.unknown("ffprobe 不可用");
        }
        try {
            Proc proc = runProcess(List.of(props.ffprobePath(), "-v", "error", "-print_format", "json",
                    "-show_format", "-show_streams", file.toString()), 20);
            if (proc.exit() != 0) {
                return MediaInfo.unknown("ffprobe 退出码 " + proc.exit());
            }
            Map<String, Object> root = VideoJson.object(proc.output());
            if (root == null) {
                return MediaInfo.unknown("ffprobe 输出不可解析");
            }
            Map<String, Object> format = root.get("format") instanceof Map<?, ?> f ? toMap(f) : Map.of();
            Double duration = parseDouble(format.get("duration"));
            String formatName = format.get("format_name") == null ? null : String.valueOf(format.get("format_name"));
            Integer width = null;
            Integer height = null;
            boolean hasVideo = false;
            boolean hasAudio = false;
            if (root.get("streams") instanceof List<?> streams) {
                for (Object item : streams) {
                    if (!(item instanceof Map<?, ?> raw)) {
                        continue;
                    }
                    Map<String, Object> stream = toMap(raw);
                    String type = String.valueOf(stream.get("codec_type"));
                    if ("video".equals(type)) {
                        hasVideo = true;
                        Double w = parseDouble(stream.get("width"));
                        Double h = parseDouble(stream.get("height"));
                        if (w != null && h != null) {
                            width = w.intValue();
                            height = h.intValue();
                        }
                    } else if ("audio".equals(type)) {
                        hasAudio = true;
                    }
                }
            }
            Integer durationSeconds = duration == null ? null : (int) Math.round(duration);
            return new MediaInfo(durationSeconds, width, height, formatName, hasVideo, hasAudio, null);
        } catch (Exception e) {
            return MediaInfo.unknown("ffprobe 失败：" + VideoModelClient.safeMessage(e));
        }
    }

    public boolean extractAudio(Path video, Path wavOut) {
        if (!ffmpegAvailable()) {
            return false;
        }
        try {
            Proc proc = runProcess(List.of(props.ffmpegPath(), "-y", "-hide_banner", "-loglevel", "error",
                    "-i", video.toString(), "-vn", "-ac", "1", "-ar", "16000", "-f", "wav", wavOut.toString()), 300);
            return proc.exit() == 0 && Files.exists(wavOut) && Files.size(wavOut) > 44;
        } catch (Exception e) {
            return false;
        }
    }

    public boolean transcodeToMp4(Path in, Path out) {
        if (!ffmpegAvailable()) {
            return false;
        }
        try {
            Proc proc = runProcess(List.of(props.ffmpegPath(), "-y", "-hide_banner", "-loglevel", "error",
                    "-i", in.toString(), "-c:v", "libx264", "-preset", "veryfast", "-crf", "28",
                    "-c:a", "aac", "-b:a", "96k", "-movflags", "+faststart", out.toString()), 900);
            return proc.exit() == 0 && Files.exists(out) && Files.size(out) > 0;
        } catch (Exception e) {
            return false;
        }
    }

    public List<Path> extractFrames(Path video, Path dir, int intervalSeconds, int maxFrames) {
        if (!ffmpegAvailable()) {
            return List.of();
        }
        try {
            Files.createDirectories(dir);
            Proc proc = runProcess(List.of(props.ffmpegPath(), "-y", "-hide_banner", "-loglevel", "error",
                    "-i", video.toString(), "-vf", "fps=1/" + Math.max(1, intervalSeconds),
                    "-frames:v", String.valueOf(Math.max(1, maxFrames)), "-q:v", "5",
                    dir.resolve("frame_%04d.jpg").toString()), 600);
            if (proc.exit() != 0) {
                return List.of();
            }
            try (Stream<Path> list = Files.list(dir)) {
                return list.filter(p -> p.getFileName().toString().endsWith(".jpg"))
                        .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                        .limit(maxFrames)
                        .toList();
            }
        } catch (Exception e) {
            return List.of();
        }
    }

    // -------------------------------------------------------------------- ASR / OCR

    /** 调用外部 ASR：POST {assetId, filename, downloadUrl, durationSeconds, language} → {segments:[...]} */
    public List<AsrSegment> asr(String assetId, String filename, String downloadUrl, Integer durationSeconds,
            String language) {
        if (!props.asrConfigured()) {
            throw new IllegalStateException("未配置 ASR 端点（INLOE_VIDEO_ASR_URL）");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("assetId", assetId);
        body.put("filename", filename);
        body.put("downloadUrl", downloadUrl);
        body.put("durationSeconds", durationSeconds);
        body.put("language", language == null ? "zh" : language);
        String response;
        try {
            response = postJson(props.asrUrl(), body, 180);
        } catch (Exception e) {
            throw new IllegalStateException("ASR 调用失败：" + VideoModelClient.safeMessage(e));
        }
        Map<String, Object> root = VideoJson.object(response);
        if (root == null || !(root.get("segments") instanceof List<?> items)) {
            throw new IllegalStateException("ASR 响应缺少 segments");
        }
        List<AsrSegment> out = new ArrayList<>();
        for (Object item : items) {
            if (!(item instanceof Map<?, ?> raw)) {
                continue;
            }
            Map<String, Object> seg = toMap(raw);
            String text = VideoJson.str(seg, "text");
            if (text == null) {
                continue;
            }
            int startMs = firstInt(seg, "startMs", "start_ms", "start");
            int endMs = firstInt(seg, "endMs", "end_ms", "end");
            if (startMs >= 0 && startMs < 1000 && endMs <= 600 && seg.containsKey("start") && !seg.containsKey("startMs")
                    && !seg.containsKey("start_ms")) {
                // 兼容秒为单位：start/end
                startMs = startMs * 1000;
                endMs = endMs * 1000;
            }
            if (endMs <= startMs) {
                endMs = startMs + 2000;
            }
            out.add(new AsrSegment(startMs, endMs, VideoJson.str(seg, "speaker"), text));
        }
        if (out.isEmpty()) {
            throw new IllegalStateException("ASR 未返回任何转写片段");
        }
        out.sort(Comparator.comparingInt(AsrSegment::startMs));
        int limit = props.maxTranscriptSegments();
        return out.size() > limit ? new ArrayList<>(out.subList(0, limit)) : out;
    }

    /** 调用外部 OCR/画面理解：POST {assetId, frames:[{seq,timeMs,imageUrl}]} → {frames:[{seq,ocrText,caption,sceneLabel}]} */
    public List<OcrResult> ocr(String assetId, List<OcrFrame> frames) {
        if (!props.ocrConfigured()) {
            throw new IllegalStateException("未配置 OCR 端点（INLOE_VIDEO_OCR_URL）");
        }
        if (frames == null || frames.isEmpty()) {
            return List.of();
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("assetId", assetId);
        body.put("frames", frames.stream().map(f -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("seq", f.seq());
            m.put("timeMs", f.timeMs());
            m.put("imageUrl", f.imageUrl());
            return m;
        }).toList());
        String response;
        try {
            response = postJson(props.ocrUrl(), body, 120);
        } catch (Exception e) {
            throw new IllegalStateException("OCR 调用失败：" + VideoModelClient.safeMessage(e));
        }
        Map<String, Object> root = VideoJson.object(response);
        if (root == null || !(root.get("frames") instanceof List<?> items)) {
            throw new IllegalStateException("OCR 响应缺少 frames");
        }
        List<OcrResult> out = new ArrayList<>();
        for (Object item : items) {
            if (!(item instanceof Map<?, ?> raw)) {
                continue;
            }
            Map<String, Object> f = toMap(raw);
            String ocr = firstStr(f, "ocrText", "ocr_text", "text");
            String caption = firstStr(f, "caption", "vlmCaption", "vlm_caption", "description");
            String scene = firstStr(f, "sceneLabel", "scene_label", "label");
            String source = firstStr(f, "source");
            out.add(new OcrResult(VideoJson.intVal(f, "seq", 0), ocr, caption, scene,
                    source == null || source.isBlank() ? "OCR+VLM" : source.trim()));
        }
        return out;
    }

    private String postJson(String url, Map<String, Object> body, int timeoutSeconds) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(timeoutSeconds))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(VideoJson.write(body), StandardCharsets.UTF_8));
        if (!props.providerToken().isEmpty()) {
            builder.header("Authorization", "Bearer " + props.providerToken());
        }
        HttpResponse<String> response = http.send(builder.build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IllegalStateException("HTTP " + response.statusCode());
        }
        return response.body();
    }

    // ------------------------------------------------------------------- helpers

    private Proc runProcess(List<String> command, long timeoutSeconds) throws IOException, InterruptedException {
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        Thread reader = new Thread(() -> {
            try (InputStream in = process.getInputStream()) {
                byte[] chunk = new byte[8192];
                int n;
                while ((n = in.read(chunk)) >= 0) {
                    if (buffer.size() < 512 * 1024) {
                        buffer.write(chunk, 0, n);
                    }
                }
            } catch (IOException ignored) {
                // 进程强制结束时忽略读取异常
            }
        });
        reader.setDaemon(true);
        reader.start();
        boolean done = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
        if (!done) {
            process.destroyForcibly();
            reader.join(1000);
            throw new IOException("命令执行超时：" + command.get(0));
        }
        reader.join(2000);
        return new Proc(process.exitValue(), buffer.toString(StandardCharsets.UTF_8));
    }

    private static Map<String, Object> toMap(Map<?, ?> raw) {
        Map<String, Object> copy = new LinkedHashMap<>();
        raw.forEach((k, v) -> copy.put(String.valueOf(k), v));
        return copy;
    }

    private static Double parseDouble(Object value) {
        if (value instanceof Number n) {
            return n.doubleValue();
        }
        if (value instanceof String s && !s.isBlank()) {
            try {
                return Double.parseDouble(s.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static String firstStr(Map<String, Object> map, String... keys) {
        for (String key : keys) {
            String value = VideoJson.str(map, key);
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private static int firstInt(Map<String, Object> map, String... keys) {
        for (String key : keys) {
            if (map.get(key) instanceof Number n) {
                return n.intValue();
            }
        }
        return 0;
    }
}
