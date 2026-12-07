package com.inloe.poc.files;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.persistence.TaskPersistence;
import com.inloe.poc.web.ApiDtos;
import jakarta.validation.Valid;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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

    private static final Logger log = LoggerFactory.getLogger(FileController.class);

    private final FileUploadService files;
    private final TaskPersistence persistence;

    public FileController(FileUploadService files, TaskPersistence persistence) {
        this.files = files;
        this.persistence = persistence;
    }

    @PostMapping("/presign")
    public Map<String, Object> presign(
            @Valid @RequestBody ApiDtos.PresignRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("projectId", request.projectId());
        detail.put("filename", request.filename());
        detail.put("sizeBytes", request.sizeBytes());
        detail.put("contentType", request.contentType());
        try {
            Map<String, Object> response = files.presign(user, request);
            detail.put("result", "SUCCESS");
            audit(user, "FILE_PRESIGNED", String.valueOf(response.get("fileId")), detail);
            return response;
        } catch (FileApiException e) {
            detail.put("code", e.code());
            detail.put("result", "FAILED");
            audit(user, "FILE_PRESIGNED", String.valueOf(request.filename()), detail);
            throw e;
        }
    }

    @PostMapping("/{fileId}/complete")
    public Map<String, Object> complete(
            @PathVariable String fileId,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        try {
            Map<String, Object> response = files.complete(user, fileId);
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("status", response.get("status"));
            detail.put("sizeBytes", response.get("sizeBytes"));
            detail.put("result", "SUCCESS");
            audit(user, "FILE_READY", fileId, detail);
            return response;
        } catch (FileApiException e) {
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("code", e.code());
            detail.put("result", "FAILED");
            detail.put("reason", e.code());
            audit(user, "FILE_READY", fileId, detail);
            throw e;
        }
    }

    private void audit(PilotUserPrincipal user, String action, String object, Map<String, Object> detail) {
        try {
            persistence.recordAudit(user.tenantId(), user.userId(), "HUMAN", action, object, detail);
        } catch (RuntimeException e) {
            log.warn("audit {} of {} failed: {}", action, object, e.getMessage());
        }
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
