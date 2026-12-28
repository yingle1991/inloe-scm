package com.inloe.poc.bid;

import com.inloe.poc.persistence.DocumentRecord;
import com.inloe.poc.persistence.DocumentStore;
import com.inloe.poc.storage.ObjectKeys;
import com.inloe.poc.storage.ObjectStorageClient;
import com.inloe.poc.storage.ObjectStorageProperties;
import com.inloe.poc.storage.ObjectStorageService;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * 项目文件上传：服务端写对象存储 → 登记 bid_document → 立即解析文本块。
 * 与任务看板的“提交招标文件”不同，这里不创建分析任务，专供招标工作台登记招标/补遗/澄清/投标/报价文件。
 */
@Service
public class BidUploadService {

    private static final long DEFAULT_MAX_BYTES = 100L * 1024 * 1024;

    /** 与原文解析器能力对齐：旧版 .doc 是二进制格式，解析出来是乱码，直接拒收并提示另存。 */
    private static final Map<String, String> CONTENT_TYPES = Map.of(
            "pdf", "application/pdf",
            "docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "txt", "text/plain",
            "md", "text/markdown");

    private static final Set<String> BID_LIKE = Set.of("bid", "boq");

    private final ObjectProvider<ObjectStorageService> storageProvider;
    private final ObjectProvider<ObjectStorageProperties> propsProvider;
    private final DocumentStore documents;
    private final BidDocumentRepository bidDocuments;
    private final BidParseService parser;

    public BidUploadService(
            ObjectProvider<ObjectStorageService> storageProvider,
            ObjectProvider<ObjectStorageProperties> propsProvider,
            DocumentStore documents,
            BidDocumentRepository bidDocuments,
            BidParseService parser) {
        this.storageProvider = storageProvider;
        this.propsProvider = propsProvider;
        this.documents = documents;
        this.bidDocuments = bidDocuments;
        this.parser = parser;
    }

    public Map<String, Object> upload(String tenantId, String projectId, String createdBy,
            byte[] bytes, String filename, String kind, String subject, String version) {
        if (kind == null || !BidConstants.DOC_KINDS.contains(kind)) {
            throw new IllegalArgumentException("文件类型须为：" + String.join("/", BidConstants.DOC_KINDS));
        }
        String cleanSubject = subject == null || subject.isBlank() ? null : subject.trim();
        if (BID_LIKE.contains(kind) && cleanSubject == null) {
            throw new IllegalArgumentException("类型为投标文件/报价清单时必须填写投标人全称");
        }
        String cleanName = safeFilename(filename);
        String contentType = contentTypeOf(cleanName);
        long maxBytes = maxBytes();
        if (bytes == null || bytes.length == 0) {
            throw new IllegalArgumentException("文件内容为空，请重新上传");
        }
        if (bytes.length > maxBytes) {
            throw new IllegalArgumentException("文件超出上限：" + bytes.length + " B，最大 " + maxBytes + " B");
        }
        ObjectStorageService storage = storageProvider.getIfAvailable();
        if (storage == null) {
            throw new IllegalArgumentException("对象存储未启用，无法上传项目文件");
        }

        String documentId = "doc_" + UUID.randomUUID().toString().replace("-", "").substring(0, 22);
        String storageKey = ObjectKeys.incomingKey(tenantId, projectId, documentId);
        String sha256 = sha256(bytes);
        documents.createPending(new DocumentRecord(documentId, tenantId, projectId, cleanName,
                contentType, bytes.length, sha256, storageKey, "PARSING", null, createdBy, null, null));
        try {
            storage.put(tenantId, projectId, storageKey, bytes, contentType);
            ObjectStorageClient.ObjectStat stat = storage.head(tenantId, projectId, storageKey);
            String etag = stat.etag() == null || stat.etag().isBlank()
                    ? sha256 : stat.etag().replace("\"", "");
            documents.markReady(documentId, etag, bytes.length, contentType);
        } catch (RuntimeException e) {
            documents.markFailed(documentId, "对象存储写入失败：" + e.getMessage());
            throw e;
        }
        bidDocuments.register(tenantId, projectId, documentId, kind, cleanSubject,
                version == null || version.isBlank() ? null : version.trim());

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("documentId", documentId);
        result.put("filename", cleanName);
        result.put("sizeBytes", bytes.length);
        try {
            Map<String, Object> parsed = parser.parse(tenantId, projectId, documentId);
            result.put("blockCount", parsed.get("blockCount"));
            result.put("pageCount", parsed.get("pageCount"));
        } catch (RuntimeException e) {
            result.put("blockCount", 0);
            result.put("parseError", e.getMessage());
        }
        return result;
    }

    public long maxBytes() {
        ObjectStorageProperties props = propsProvider.getIfAvailable();
        return props == null || props.maxObjectBytes() <= 0 ? DEFAULT_MAX_BYTES : props.maxObjectBytes();
    }

    private static String contentTypeOf(String filename) {
        int dot = filename.lastIndexOf('.');
        String ext = dot < 0 ? "" : filename.substring(dot + 1).toLowerCase(Locale.ROOT);
        if ("doc".equals(ext)) {
            throw new IllegalArgumentException("旧版 .doc 暂不支持原文解析，请另存为 .docx 后上传");
        }
        String contentType = CONTENT_TYPES.get(ext);
        if (contentType == null) {
            throw new IllegalArgumentException("仅支持 PDF、Word（.docx）、Excel（.xlsx）与纯文本（.txt/.md）");
        }
        return contentType;
    }

    private static String safeFilename(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("文件名不能为空");
        }
        String normalized = raw.replace('\\', '/');
        String name = normalized.substring(normalized.lastIndexOf('/') + 1).trim();
        if (name.isEmpty()) {
            throw new IllegalArgumentException("文件名不能为空");
        }
        return name.length() > 255 ? name.substring(0, 255) : name;
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }
}
