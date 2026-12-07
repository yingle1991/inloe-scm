package com.inloe.poc.bid;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/** bid_document 的招采视图：登记字段 + 上传状态 + 解析状态。 */
public record BidDocumentView(
        String documentId,
        String tenantId,
        String projectId,
        String filename,
        String kind,
        String subject,
        String version,
        String contentType,
        long sizeBytes,
        String contentHash,
        String storageKey,
        String status,
        String parseStatus,
        int pageCount,
        String runtimeFileId,
        LocalDateTime createdAt) {

    public Map<String, Object> toMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("documentId", documentId);
        map.put("projectId", projectId);
        map.put("filename", filename);
        map.put("kind", kind);
        map.put("subject", subject);
        map.put("version", version);
        map.put("contentType", contentType);
        map.put("sizeBytes", sizeBytes);
        map.put("contentHash", contentHash);
        map.put("status", status);
        map.put("parseStatus", parseStatus);
        map.put("pageCount", pageCount);
        map.put("runtimeFileId", runtimeFileId);
        map.put("createdAt", createdAt == null ? null : createdAt.toString());
        return map;
    }
}
