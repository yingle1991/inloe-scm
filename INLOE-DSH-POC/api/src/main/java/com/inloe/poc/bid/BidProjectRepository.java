package com.inloe.poc.bid;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 项目元信息读写；导出件标题用项目名，缺记录时由调用方回退到 projectId。 */
@Repository
public class BidProjectRepository {

    private static final String COLUMNS = "project_id, tenant_id, org_id, name, code, buyer, bidder_role,"
            + " deadline, stage, note, created_at";

    private final JdbcTemplate jdbc;

    public BidProjectRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<String> findName(String tenantId, String projectId) {
        List<String> names = jdbc.query(
                "SELECT name FROM bid_project WHERE tenant_id = ? AND project_id = ? AND deleted_at IS NULL",
                (rs, rowNum) -> rs.getString(1), tenantId, projectId);
        return names.stream().findFirst();
    }

    public Optional<BidProject> find(String tenantId, String projectId) {
        return jdbc.query(
                "SELECT " + COLUMNS + " FROM bid_project"
                        + " WHERE tenant_id = ? AND project_id = ? AND deleted_at IS NULL",
                (rs, rowNum) -> map(rs), tenantId, projectId).stream().findFirst();
    }

    public List<BidProjectSummary> listSummaries(String tenantId, int limit) {
        return listSummaries(tenantId, null, limit);
    }

    /** orgIds 为 null 表示管理员不过滤；空集合返回空列表。 */
    public List<BidProjectSummary> listSummaries(String tenantId, java.util.Set<String> orgIds, int limit) {
        StringBuilder where = new StringBuilder(" WHERE p.tenant_id = ? AND p.deleted_at IS NULL");
        List<Object> args = new java.util.ArrayList<>();
        args.add(tenantId);
        if (orgIds != null) {
            if (orgIds.isEmpty()) {
                return List.of();
            }
            where.append(" AND p.org_id IN (")
                    .append(String.join(",", java.util.Collections.nCopies(orgIds.size(), "?")))
                    .append(")");
            args.addAll(orgIds);
        }
        args.add(limit);
        return jdbc.query(
                "SELECT p." + COLUMNS.replace(", ", ", p.") + ","
                        + " (SELECT COUNT(*) FROM bid_document d"
                        + "   WHERE d.tenant_id = p.tenant_id AND d.project_id = p.project_id) AS doc_count,"
                        + " (SELECT COUNT(*) FROM bid_clause c"
                        + "   WHERE c.tenant_id = p.tenant_id AND c.project_id = p.project_id) AS clause_count,"
                        + " (SELECT COUNT(*) FROM bid_finding f"
                        + "   WHERE f.tenant_id = p.tenant_id AND f.project_id = p.project_id) AS finding_count"
                        + " FROM bid_project p" + where
                        + " ORDER BY p.created_at DESC, p.project_id DESC LIMIT ?",
                (rs, rowNum) -> new BidProjectSummary(map(rs), rs.getLong("doc_count"),
                        rs.getLong("clause_count"), rs.getLong("finding_count")),
                args.toArray());
    }

    public BidProject create(String tenantId, String name, String code, String buyer, String stage,
            String note) {
        return create(tenantId, null, name, code, buyer, stage, note);
    }

    public BidProject create(String tenantId, String orgId, String name, String code, String buyer, String stage,
            String note) {
        return create(tenantId, orgId, name, code, buyer, stage, note, "BIDDER");
    }

    public BidProject create(String tenantId, String orgId, String name, String code, String buyer, String stage,
            String note, String bidderRole) {
        String projectId = newId();
        jdbc.update(
                "INSERT INTO bid_project (project_id, tenant_id, org_id, name, code, buyer, stage, note, bidder_role)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                projectId, tenantId, orgId, name, code, buyer, stage, note, bidderRole);
        return find(tenantId, projectId)
                .orElseThrow(() -> new IllegalStateException("项目写入后读取失败：" + projectId));
    }

    static String newId() {
        String hex = UUID.randomUUID().toString().replace("-", "");
        return "prj_" + hex.substring(0, 22);
    }

    private static BidProject map(ResultSet rs) throws SQLException {
        Timestamp deadline = rs.getTimestamp("deadline");
        Timestamp createdAt = rs.getTimestamp("created_at");
        return new BidProject(
                rs.getString("project_id"),
                rs.getString("tenant_id"),
                rs.getString("name"),
                rs.getString("code"),
                rs.getString("buyer"),
                rs.getString("bidder_role"),
                deadline == null ? null : deadline.toLocalDateTime(),
                rs.getString("stage"),
                rs.getString("note"),
                createdAt == null ? null : createdAt.toLocalDateTime(),
                rs.getString("org_id"));
    }
}
