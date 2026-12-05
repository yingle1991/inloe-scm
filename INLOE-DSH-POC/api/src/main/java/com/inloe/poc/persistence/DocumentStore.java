package com.inloe.poc.persistence;

import java.util.Optional;

/**
 * 文件直传元数据仓库。预签名时登记 PARSING，校验通过置 READY，失败置 FAILED。
 */
public interface DocumentStore {

    void createPending(DocumentRecord document);

    Optional<DocumentRecord> find(String documentId);

    void markReady(String documentId, String etag, long sizeBytes, String contentType);

    void markFailed(String documentId, String reason);

    void linkTask(String documentId, String taskId, String runtimeFileId);
}
