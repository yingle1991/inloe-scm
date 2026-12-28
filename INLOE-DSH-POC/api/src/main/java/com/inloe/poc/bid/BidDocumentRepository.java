package com.inloe.poc.bid;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * bid_document 招采侧读写：登记（kind/subject/version）与解析状态推进。
 * 所有查询按 tenant_id + project_id 收口，跨项目文档视为不存在。
 */
@Repository
public class BidDocumentRepository {

    private static final String COLUMNS = """
            document_id, tenant_id, project_id, filename, kind, subject, version,
            content_type, COALESCE(size_bytes, 0) AS size_bytes, content_hash, storage_key,
            status, COALESCE(parse_status, 'STORED') AS parse_status, COALESCE(page_count, 0) AS page_count,
            runtime_file_id, created_at
            """;

    private final JdbcTemplate jdbc;

    public BidDocumentRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<BidDocumentView> find(String tenantId, String projectId, String documentId) {
        return jdbc.query(
                "SELECT " + COLUMNS + " FROM bid_document WHERE tenant_id = ? AND project_id = ? AND document_id = ?",
                BidDocumentRepository::map, tenantId, projectId, documentId).stream().findFirst();
    }

    /** 按租户 + 文档 ID 查（任务看板选择文件时项目从文档反查，管理员可跨项目）。 */
    public Optional<BidDocumentView> findInTenant(String tenantId, String documentId) {
        return jdbc.query(
                "SELECT " + COLUMNS + " FROM bid_document WHERE tenant_id = ? AND document_id = ?",
                BidDocumentRepository::map, tenantId, documentId).stream().findFirst();
    }

    public Optional<BidDocumentView> findByRuntimeFileId(String tenantId, String projectId, String runtimeFileId) {
        return jdbc.query(
                "SELECT " + COLUMNS
                        + " FROM bid_document WHERE tenant_id = ? AND project_id = ? AND runtime_file_id = ?"
                        + " ORDER BY created_at DESC LIMIT 1",
                BidDocumentRepository::map, tenantId, projectId, runtimeFileId).stream().findFirst();
    }

    public List<BidDocumentView> list(String tenantId, String projectId, String kind, String subject, int limit) {
        StringBuilder sql = new StringBuilder("SELECT " + COLUMNS + " FROM bid_document WHERE tenant_id = ? AND project_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        args.add(projectId);
        if (kind != null && !kind.isBlank()) {
            sql.append(" AND kind = ?");
            args.add(kind);
        }
        if (subject != null && !subject.isBlank()) {
            sql.append(" AND LOCATE(?, subject) > 0");
            args.add(subject);
        }
        sql.append(" ORDER BY created_at DESC LIMIT ?");
        args.add(limit);
        return jdbc.query(sql.toString(), BidDocumentRepository::map, args.toArray());
    }

    public long count(String tenantId, String projectId) {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM bid_document WHERE tenant_id = ? AND project_id = ?",
                Long.class, tenantId, projectId);
        return count == null ? 0L : count;
    }

    /**
     * 任务看板可选的已解析项目文件：仅 READY + PARSED，且桥接抽取器支持的 PDF/Word/文本。
     * projectId 为空时跨项目列出（管理员）。
     */
    public List<Map<String, Object>> listParsedForAnalysis(String tenantId, String projectId, int limit) {
        StringBuilder sql = new StringBuilder("""
                SELECT d.document_id, d.project_id, p.name AS project_name, d.filename, d.kind, d.subject, d.version
                FROM bid_document d
                LEFT JOIN bid_project p ON p.project_id = d.project_id AND p.tenant_id = d.tenant_id
                WHERE d.tenant_id = ?
                  AND d.status = 'READY'
                  AND COALESCE(d.parse_status, '') = 'PARSED'
                  AND LOWER(d.filename) NOT LIKE '%.xlsx'
                """);
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        if (projectId != null && !projectId.isBlank()) {
            sql.append(" AND d.project_id = ?");
            args.add(projectId);
        }
        sql.append(" ORDER BY d.created_at DESC LIMIT ?");
        args.add(limit);
        return jdbc.query(sql.toString(), (rs, rowNum) -> {
            Map<String, Object> row = new java.util.LinkedHashMap<>();
            row.put("documentId", rs.getString("document_id"));
            row.put("projectId", rs.getString("project_id"));
            row.put("projectName", rs.getString("project_name"));
            row.put("filename", rs.getString("filename"));
            row.put("kind", rs.getString("kind"));
            row.put("subject", rs.getString("subject"));
            row.put("version", rs.getString("version"));
            return row;
        }, args.toArray());
    }

    /** 成套文件按投标人取：subject 精确匹配，供评判池与导出复用。 */
    public List<BidDocumentView> listBySubject(String tenantId, String projectId, String subject, int limit) {
        return jdbc.query(
                "SELECT " + COLUMNS + " FROM bid_document"
                        + " WHERE tenant_id = ? AND project_id = ? AND subject = ?"
                        + " ORDER BY created_at DESC LIMIT ?",
                BidDocumentRepository::map, tenantId, projectId, subject, limit);
    }

    /** 成套证据只聚合投标/报价清单文件；subject 为空的历史文件不参与。 */
    public List<Map<String, Object>> listBidders(String tenantId, String projectId) {
        return jdbc.queryForList(
                """
                SELECT subject,
                       COUNT(*) AS doc_count,
                       GROUP_CONCAT(document_id ORDER BY created_at) AS document_ids,
                       SUM(CASE WHEN ps = 'PARSED' THEN 1 ELSE 0 END) AS parsed,
                       SUM(CASE WHEN ps = 'FAILED' THEN 1 ELSE 0 END) AS failed,
                       SUM(CASE WHEN ps = 'STORED' THEN 1 ELSE 0 END) AS stored_count,
                       SUM(blocks) AS blocks
                FROM (
                    SELECT d.subject, d.document_id, d.created_at,
                           COALESCE(d.parse_status, 'STORED') AS ps,
                           (SELECT COUNT(*) FROM bid_block b WHERE b.document_id = d.document_id) AS blocks
                    FROM bid_document d
                    WHERE d.tenant_id = ? AND d.project_id = ?
                      AND d.subject IS NOT NULL AND d.subject <> ''
                      AND d.kind IN ('bid', 'boq')
                ) t
                GROUP BY subject
                ORDER BY doc_count DESC, subject
                """,
                tenantId, projectId);
    }

    /** 改标投标人：只允许投标/报价清单文件，避免把招标文件错归到某家投标人。 */
    public int setSubject(String tenantId, String projectId, String documentId, String subject) {
        return jdbc.update(
                "UPDATE bid_document SET subject = ?"
                        + " WHERE tenant_id = ? AND project_id = ? AND document_id = ? AND kind IN ('bid', 'boq')",
                subject, tenantId, projectId, documentId);
    }

    public long countBySubject(String tenantId, String projectId, String subject, String kind) {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM bid_document WHERE tenant_id = ? AND project_id = ?"
                        + " AND subject = ? AND kind = ?",
                Long.class, tenantId, projectId, subject, kind);
        return count == null ? 0L : count;
    }

    /** 登记/改登：kind 必填；subject 为空时保留原值；解析状态缺失时补 STORED。 */
    public int register(String tenantId, String projectId, String documentId,
            String kind, String subject, String version) {
        return jdbc.update(
                """
                UPDATE bid_document
                SET kind = ?, subject = COALESCE(?, subject), version = COALESCE(?, version),
                    parse_status = COALESCE(parse_status, 'STORED')
                WHERE tenant_id = ? AND project_id = ? AND document_id = ?
                """,
                kind, subject, version, tenantId, projectId, documentId);
    }

    public void markParseStatus(String documentId, String status, String reason, Integer pageCount) {
        jdbc.update(
                """
                UPDATE bid_document
                SET parse_status = ?, failure_reason = ?, page_count = COALESCE(?, page_count)
                WHERE document_id = ?
                """,
                status, reason, pageCount, documentId);
    }

    private static BidDocumentView map(ResultSet rs, int rowNum) throws SQLException {
        return new BidDocumentView(
                rs.getString("document_id"),
                rs.getString("tenant_id"),
                rs.getString("project_id"),
                rs.getString("filename"),
                rs.getString("kind"),
                rs.getString("subject"),
                rs.getString("version"),
                rs.getString("content_type"),
                rs.getLong("size_bytes"),
                rs.getString("content_hash"),
                rs.getString("storage_key"),
                rs.getString("status"),
                rs.getString("parse_status"),
                rs.getInt("page_count"),
                rs.getString("runtime_file_id"),
                rs.getTimestamp("created_at") == null ? null : rs.getTimestamp("created_at").toLocalDateTime());
    }
}
