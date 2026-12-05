package com.inloe.poc.files;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.web.ApiDtos;
import jakarta.validation.Valid;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 业务侧直传 API：预签名 -> 客户端 PUT -> 完成校验。
 * 仅在 inloe.object-storage.enabled=true 时注册；关闭时接口不存在。
 */
@RestController
@RequestMapping("/api/files")
@ConditionalOnProperty(prefix = "inloe.object-storage", name = "enabled", havingValue = "true")
public class FileController {

    private final FileUploadService files;

    public FileController(FileUploadService files) {
        this.files = files;
    }

    @PostMapping("/presign")
    public Map<String, Object> presign(
            @Valid @RequestBody ApiDtos.PresignRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return files.presign(user, request);
    }

    @PostMapping("/{fileId}/complete")
    public Map<String, Object> complete(
            @PathVariable String fileId,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return files.complete(user, fileId);
    }

    @GetMapping("/{fileId}")
    public Map<String, Object> get(
            @PathVariable String fileId,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return files.get(user, fileId);
    }

    @ExceptionHandler(FileApiException.class)
    public ResponseEntity<Map<String, Object>> handle(FileApiException e) {
        return ResponseEntity.status(HttpStatus.valueOf(e.status()))
                .body(Map.of("error", Map.of("code", e.code(), "message", String.valueOf(e.getMessage()))));
    }
}
