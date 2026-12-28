package com.inloe.poc.persistence;

import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * bid_document 的 JDBC 实现；状态只按 PARSING -> READY/FAILED 推进。
 */
@Repository
public class JdbcDocumentStore implements DocumentStore {

    private final JdbcTemplate jdbc;

    public JdbcDocumentStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void createPending(DocumentRecord document) {
        jdbc.update(
                """
                INSERT INTO bid_document
                  (document_id, tenant_id, project_id, filename, version, page_count,
                   content_hash, status, storage_key, created_by, size_bytes, content_type)
                VALUES (?, ?, ?, ?, 'V1.0', 0, ?, 'PARSING', ?, ?, ?, ?)
                """,
                document.documentId(),
                document.tenantId(),
                document.projectId(),
                document.filename(),
                document.sha256(),
                document.storageKey(),
                document.createdBy(),
                document.sizeBytes(),
                document.contentType());
    }

    @Override
    public Optional<DocumentRecord> find(String documentId) {
        return jdbc.query(
                """
                SELECT document_id, tenant_id, project_id, filename, content_type, size_bytes,
                       content_hash, storage_key, status, etag, created_by, task_id, runtime_file_id
                FROM bid_document
                WHERE document_id = ?
                """,
                (rs, rowNum) -> new DocumentRecord(
                        rs.getString("document_id"),
                        rs.getString("tenant_id"),
                        rs.getString("project_id"),
                        rs.getString("filename"),
                        rs.getString("content_type"),
                        rs.getLong("size_bytes"),
                        rs.getString("content_hash"),
                        rs.getString("storage_key"),
                        rs.getString("status"),
                        rs.getString("etag"),
                        rs.getString("created_by"),
                        rs.getString("task_id"),
                        rs.getString("runtime_file_id")),
                documentId).stream().findFirst();
    }

    @Override
    public void markReady(String documentId, String etag, long sizeBytes, String contentType) {
        jdbc.update(
                """
                UPDATE bid_document
                SET status = 'READY', etag = ?, size_bytes = ?, content_type = ?,
                    parse_status = COALESCE(parse_status, 'STORED'),
                    failure_reason = NULL, uploaded_at = CURRENT_TIMESTAMP(3)
                WHERE document_id = ? AND status = 'PARSING'
                """,
                etag,
                sizeBytes,
                contentType,
                documentId);
    }

    @Override
    public void markFailed(String documentId, String reason) {
        jdbc.update(
                """
                UPDATE bid_document
                SET status = 'FAILED', failure_reason = ?
                WHERE document_id = ? AND status = 'PARSING'
                """,
                reason,
                documentId);
    }

    @Override
    public void linkTask(String documentId, String taskId, String runtimeFileId) {
        jdbc.update(
                """
                UPDATE bid_document
                SET task_id = COALESCE(task_id, ?), runtime_file_id = COALESCE(runtime_file_id, ?)
                WHERE document_id = ?
                """,
                taskId,
                runtimeFileId,
                documentId);
        jdbc.update(
                """
                INSERT INTO bid_document_task (tenant_id, project_id, document_id, task_id, created_by)
                SELECT tenant_id, project_id, document_id, ?, created_by
                FROM bid_document WHERE document_id = ?
                ON DUPLICATE KEY UPDATE created_by = VALUES(created_by)
                """,
                taskId,
                documentId);
    }
}
