package com.inloe.poc.files;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.persistence.DocumentRecord;
import com.inloe.poc.persistence.DocumentStore;
import com.inloe.poc.storage.ObjectKeys;
import com.inloe.poc.storage.ObjectStorageClient;
import com.inloe.poc.storage.ObjectStorageException;
import com.inloe.poc.storage.ObjectStorageProperties;
import com.inloe.poc.storage.ObjectStorageService;
import com.inloe.poc.web.ApiDtos;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;

/**
 * 直传业务入口：鉴权后签发预签名 PUT，上传完成再做大小/类型/SHA-256 校验并归集元数据。
 * 客户端只拿到限时 URL 与对象键，不接触存储凭据。
 */
public class FileUploadService {

    private static final Set<String> ALLOWED_CONTENT_TYPES = Set.of(
            "application/pdf",
            "application/msword",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "text/plain",
            "text/markdown");

    private final ObjectStorageService storage;
    private final ObjectStorageProperties props;
    private final DocumentStore documents;
    private volatile boolean bucketReady;

    public FileUploadService(ObjectStorageService storage, ObjectStorageProperties props, DocumentStore documents) {
        this.storage = storage;
        this.props = props;
        this.documents = documents;
    }

    public Map<String, Object> presign(PilotUserPrincipal user, ApiDtos.PresignRequest request) {
        requireSubmitter(user);
        String projectId = resolveProject(user, request.projectId());
        ensureBucketReady();
        String filename = safeFilename(request.filename());
        String contentType = normalizeContentType(request.contentType());
        long size = request.sizeBytes();
        if (size <= 0 || size > props.maxObjectBytes()) {
            throw new FileApiException(413, "FILE_TOO_LARGE",
                    "文件大小超出范围：" + size + "，上限 " + props.maxObjectBytes());
        }

        String documentId = newDocumentId();
        String storageKey = ObjectKeys.incomingKey(user.tenantId(), projectId, documentId);
        DocumentRecord document = new DocumentRecord(
                documentId,
                user.tenantId(),
                projectId,
                filename,
                contentType,
                size,
                request.sha256().toLowerCase(Locale.ROOT),
                storageKey,
                "PARSING",
                null,
                user.userId(),
                null,
                null);
        documents.createPending(document);

        ObjectStorageClient.PresignedUrl presigned = storage.presignPut(user.tenantId(), projectId, storageKey, contentType);
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("fileId", documentId);
        response.put("storageKey", storageKey);
        response.put("method", "PUT");
        response.put("uploadUrl", presigned.url());
        response.put("expiresAt", presigned.expiresAt().toString());
        response.put("headers", Map.of("Content-Type", contentType));
        response.put("status", "PARSING");
        return response;
    }

    public Map<String, Object> complete(PilotUserPrincipal user, String fileId) {
        DocumentRecord document = requireOwned(user, fileId);
        if ("READY".equals(document.status())) {
            return describe(document);
        }
        if (!"PARSING".equals(document.status())) {
            throw new FileApiException(409, "DOCUMENT_STATE_CONFLICT",
                    "文件状态为 " + document.status() + "，不能完成上传");
        }

        ObjectStorageClient.ObjectStat stat;
        try {
            stat = storage.verifyUpload(
                    document.tenantId(), document.projectId(), document.storageKey(),
                    document.sizeBytes(), document.sha256(), document.contentType());
        } catch (ObjectStorageException e) {
            documents.markFailed(document.documentId(), e.code());
            throw new FileApiException(statusFor(e), e.code(), e.getMessage());
        }

        String etag = stat.etag() == null ? "" : stat.etag().replace("\"", "");
        String contentType = stat.contentType() == null ? document.contentType() : stat.contentType();
        documents.markReady(document.documentId(), etag, stat.size(), contentType);
        DocumentRecord ready = documents.find(document.documentId()).orElseThrow(
                () -> new IllegalStateException("文件元数据消失：" + document.documentId()));
        return describe(ready);
    }

    public Map<String, Object> get(PilotUserPrincipal user, String fileId) {
        return describe(requireOwned(user, fileId));
    }

    private DocumentRecord requireOwned(PilotUserPrincipal user, String fileId) {
        DocumentRecord document = documents.find(fileId).orElseThrow(
                () -> new FileApiException(404, "DOCUMENT_NOT_FOUND", "文件不存在：" + fileId));
        if (!user.tenantId().equals(document.tenantId())) {
            throw new AccessDeniedException("无权访问该文件");
        }
        boolean admin = isAdmin(user);
        if (!admin && !user.userId().equals(document.createdBy())) {
            throw new AccessDeniedException("无权访问该文件");
        }
        if (!admin && (user.projectId() == null || !user.projectId().equals(document.projectId()))) {
            throw new AccessDeniedException("无权访问该文件");
        }
        return document;
    }

    private static Map<String, Object> describe(DocumentRecord document) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("fileId", document.documentId());
        response.put("status", document.status());
        response.put("filename", document.filename());
        response.put("contentType", document.contentType());
        response.put("sizeBytes", document.sizeBytes());
        response.put("sha256", document.sha256());
        response.put("etag", document.etag());
        response.put("storageKey", document.storageKey());
        response.put("taskId", document.taskId());
        return response;
    }

    private void ensureBucketReady() {
        if (bucketReady) {
            return;
        }
        try {
            storage.ensureBucket();
            bucketReady = true;
        } catch (ObjectStorageException e) {
            throw new FileApiException(502, e.code(), "对象存储不可用：" + e.getMessage());
        }
    }

    private static void requireSubmitter(PilotUserPrincipal user) {
        if (!"SUBMITTER".equals(user.role()) && !isAdmin(user)) {
            throw new AccessDeniedException("当前角色不能上传文件");
        }
    }

    private static String resolveProject(PilotUserPrincipal user, String requested) {
        if (isAdmin(user)) {
            if (requested == null || requested.isBlank()) {
                throw new FileApiException(400, "PROJECT_REQUIRED", "管理员上传文件须指定项目编号");
            }
            return requested;
        }
        if (user.projectId() == null) {
            throw new AccessDeniedException("账号未绑定项目，不能上传文件");
        }
        if (!user.projectId().equals(requested)) {
            throw new AccessDeniedException("不能向其他项目上传文件");
        }
        return user.projectId();
    }

    private static boolean isAdmin(PilotUserPrincipal user) {
        return "ADMIN".equals(user.role());
    }

    private static int statusFor(ObjectStorageException e) {
        return switch (e.code()) {
            case ObjectStorageException.SCOPE_DENIED -> 403;
            case ObjectStorageException.OBJECT_NOT_FOUND -> 404;
            case ObjectStorageException.OBJECT_TOO_LARGE -> 413;
            case ObjectStorageException.OBJECT_SIZE_MISMATCH,
                 ObjectStorageException.OBJECT_CONTENT_TYPE_MISMATCH,
                 ObjectStorageException.OBJECT_HASH_MISMATCH -> 422;
            default -> 502;
        };
    }

    private static String normalizeContentType(String raw) {
        int idx = raw.indexOf(';');
        String value = (idx >= 0 ? raw.substring(0, idx) : raw).trim().toLowerCase(Locale.ROOT);
        if (!ALLOWED_CONTENT_TYPES.contains(value)) {
            throw new FileApiException(415, "FILE_TYPE_UNSUPPORTED",
                    "仅支持 PDF、Word（.doc/.docx）、Excel（.xlsx）和纯文本（.txt/.md）：" + value);
        }
        return value;
    }

    private static String safeFilename(String raw) {
        String normalized = raw.replace('\\', '/');
        String name = normalized.substring(normalized.lastIndexOf('/') + 1).trim();
        if (name.isEmpty()) {
            throw new FileApiException(400, "FILE_NAME_INVALID", "文件名不能为空");
        }
        return name.length() > 255 ? name.substring(0, 255) : name;
    }

    private static String newDocumentId() {
        String hex = UUID.randomUUID().toString().replace("-", "");
        return "doc_" + hex.substring(0, 22);
    }
}
