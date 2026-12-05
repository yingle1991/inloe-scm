package com.inloe.poc.persistence;

/**
 * bid_document 的直传视图：上传前登记、校验后归集，任务创建时回填 task_id。
 */
public record DocumentRecord(
        String documentId,
        String tenantId,
        String projectId,
        String filename,
        String contentType,
        long sizeBytes,
        String sha256,
        String storageKey,
        String status,
        String etag,
        String createdBy,
        String taskId,
        String runtimeFileId) {
}
