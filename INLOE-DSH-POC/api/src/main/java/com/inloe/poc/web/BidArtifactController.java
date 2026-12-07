package com.inloe.poc.web;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.bid.BidExportService;
import com.inloe.poc.bid.tools.BidToolException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 产物下载：登录用户按租户/项目范围换取短时预签名地址，不暴露存储键。 */
@RestController
@RequestMapping("/api/bid/artifacts")
public class BidArtifactController {

    private final BidExportService exports;

    public BidArtifactController(BidExportService exports) {
        this.exports = exports;
    }

    @GetMapping("/{artifactId}")
    public ResponseEntity<byte[]> download(
            @PathVariable String artifactId,
            @RequestParam(name = "projectId", required = false) String projectId,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        if (user == null) {
            throw BidToolException.forbidden("未登录");
        }
        String pid = projectId == null || projectId.isBlank() ? user.projectId() : projectId;
        if (pid == null || pid.isBlank()) {
            throw BidToolException.badParam("缺少 projectId");
        }
        if (!"ADMIN".equalsIgnoreCase(user.role()) && !pid.equals(user.projectId())) {
            throw BidToolException.forbidden("无权下载其他项目的产物");
        }
        BidExportService.Download download = exports.download(user.tenantId(), pid, artifactId);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(download.name(), StandardCharsets.UTF_8).build().toString())
                .contentType(MediaType.parseMediaType(download.contentType()))
                .body(download.content());
    }

    @ExceptionHandler(BidToolException.class)
    public ResponseEntity<Map<String, Object>> handle(BidToolException e) {
        return ResponseEntity.status(HttpStatus.valueOf(e.status()))
                .body(Map.of("error", Map.of("code", e.code(), "message", String.valueOf(e.getMessage()))));
    }
}
