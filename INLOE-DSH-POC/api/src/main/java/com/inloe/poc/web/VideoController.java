package com.inloe.poc.web;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.video.VideoDtos;
import com.inloe.poc.video.VideoException;
import com.inloe.poc.video.VideoService;
import jakarta.validation.Valid;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 视频知识模块 REST API：上传预签名、解析状态、转写/关键帧/解析结论、人工复核确认、
 * 混合知识切片检索问答、千帆知识库同步包导出。写操作遵循会话 Cookie + CSRF，数据范围按租户/组织过滤。
 */
@RestController
@RequestMapping("/api/videos")
public class VideoController {

    private static final MediaType NDJSON_UTF8 = MediaType.parseMediaType("application/x-ndjson;charset=UTF-8");

    private final VideoService videos;

    public VideoController(VideoService videos) {
        this.videos = videos;
    }

    @GetMapping
    public Map<String, Object> list(
            @AuthenticationPrincipal PilotUserPrincipal user,
            @RequestParam(value = "query", required = false) String query,
            @RequestParam(value = "category", required = false) String category,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "limit", required = false) Integer limit) {
        return videos.list(videos.viewerFor(user), query, category, status, limit);
    }

    @PostMapping("/uploads")
    public Map<String, Object> presignUpload(
            @AuthenticationPrincipal PilotUserPrincipal user,
            @Valid @RequestBody VideoDtos.UploadRequest request) {
        return videos.presignUpload(videos.viewerFor(user), request);
    }

    @GetMapping("/search")
    public Map<String, Object> search(
            @AuthenticationPrincipal PilotUserPrincipal user,
            @RequestParam("q") String query,
            @RequestParam(value = "assetId", required = false) String assetId,
            @RequestParam(value = "limit", required = false) Integer limit) {
        return videos.search(videos.viewerFor(user), query, assetId, limit);
    }

    @GetMapping("/{assetId}")
    public Map<String, Object> detail(
            @AuthenticationPrincipal PilotUserPrincipal user,
            @PathVariable String assetId) {
        return videos.detail(videos.viewerFor(user), assetId);
    }

    @PatchMapping("/{assetId}")
    public Map<String, Object> update(
            @AuthenticationPrincipal PilotUserPrincipal user,
            @PathVariable String assetId,
            @Valid @RequestBody VideoDtos.UpdateRequest request) {
        return videos.update(videos.viewerFor(user), assetId, request);
    }

    @DeleteMapping("/{assetId}")
    public Map<String, Object> delete(
            @AuthenticationPrincipal PilotUserPrincipal user,
            @PathVariable String assetId) {
        return videos.delete(videos.viewerFor(user), assetId);
    }

    @PostMapping("/{assetId}/complete")
    public Map<String, Object> complete(
            @AuthenticationPrincipal PilotUserPrincipal user,
            @PathVariable String assetId) {
        return videos.completeUpload(videos.viewerFor(user), assetId);
    }

    @PostMapping("/{assetId}/reprocess")
    public Map<String, Object> reprocess(
            @AuthenticationPrincipal PilotUserPrincipal user,
            @PathVariable String assetId) {
        return videos.reprocess(videos.viewerFor(user), assetId);
    }

    @PostMapping("/{assetId}/subtitle/uploads")
    public Map<String, Object> presignSubtitle(
            @AuthenticationPrincipal PilotUserPrincipal user,
            @PathVariable String assetId,
            @Valid @RequestBody VideoDtos.SubtitleUploadRequest request) {
        return videos.presignSubtitle(videos.viewerFor(user), assetId, request);
    }

    @PostMapping("/{assetId}/subtitle/complete")
    public Map<String, Object> completeSubtitle(
            @AuthenticationPrincipal PilotUserPrincipal user,
            @PathVariable String assetId,
            @RequestBody(required = false) VideoDtos.SubtitleCompleteRequest request) {
        return videos.completeSubtitle(videos.viewerFor(user), assetId, request);
    }

    @PutMapping("/{assetId}/analysis")
    public Map<String, Object> saveAnalysis(
            @AuthenticationPrincipal PilotUserPrincipal user,
            @PathVariable String assetId,
            @Valid @RequestBody VideoDtos.AnalysisSaveRequest request) {
        return videos.saveAnalysis(videos.viewerFor(user), assetId, request);
    }

    @PostMapping("/{assetId}/analysis/confirm")
    public Map<String, Object> confirmAnalysis(
            @AuthenticationPrincipal PilotUserPrincipal user,
            @PathVariable String assetId,
            @RequestBody(required = false) VideoDtos.ConfirmRequest request) {
        return videos.confirmAnalysis(videos.viewerFor(user), assetId, request);
    }

    @PostMapping("/{assetId}/kb-sync")
    public Map<String, Object> kbSync(
            @AuthenticationPrincipal PilotUserPrincipal user,
            @PathVariable String assetId,
            @Valid @RequestBody VideoDtos.KbSyncRequest request) {
        return videos.kbSync(videos.viewerFor(user), assetId, request);
    }

    @GetMapping("/{assetId}/kb-sync/{syncId}")
    public ResponseEntity<byte[]> kbSyncPackage(
            @AuthenticationPrincipal PilotUserPrincipal user,
            @PathVariable String assetId,
            @PathVariable String syncId) {
        Map<String, Object> pack = videos.kbSyncPackage(videos.viewerFor(user), assetId, syncId);
        String filename = String.valueOf(pack.get("filename"));
        String content = String.valueOf(pack.get("content"));
        return ResponseEntity.ok()
                .contentType(NDJSON_UTF8)
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(filename, StandardCharsets.UTF_8).build().toString())
                .body(content.getBytes(StandardCharsets.UTF_8));
    }

    @PostMapping("/{assetId}/qa")
    public Map<String, Object> qa(
            @AuthenticationPrincipal PilotUserPrincipal user,
            @PathVariable String assetId,
            @Valid @RequestBody VideoDtos.QaRequest request) {
        return videos.qa(videos.viewerFor(user), assetId, request);
    }

    @ExceptionHandler(VideoException.class)
    public ResponseEntity<Map<String, Object>> videoError(VideoException e) {
        return ResponseEntity.status(e.status())
                .body(Map.of("error", Map.of("code", e.code(), "message", String.valueOf(e.getMessage()))));
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<Map<String, Object>> denied(AccessDeniedException e) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(Map.of("error", Map.of("code", VideoException.FORBIDDEN,
                        "message", e.getMessage() == null ? "无权执行该操作" : e.getMessage())));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, Object>> invalid(MethodArgumentNotValidException e) {
        String message = e.getBindingResult().getFieldErrors().stream()
                .findFirst()
                .map(err -> err.getField() + " " + err.getDefaultMessage())
                .orElse("请求参数不合法");
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(Map.of("error", Map.of("code", "VALIDATION_ERROR", "message", message)));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, Object>> unreadable(HttpMessageNotReadableException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(Map.of("error", Map.of("code", "VALIDATION_ERROR", "message", "请求体不是合法的 JSON")));
    }
}
