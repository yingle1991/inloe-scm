package com.inloe.poc.org;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** 组织树与例外授权存储；组织路径由服务端维护，客户端不能直接改 path。 */
@Repository
public class OrgRepository {

    private static final String COLUMNS = "org_id, tenant_id, parent_id, code, name, path, depth, sort_no,"
            + " status, created_at";

    private final JdbcTemplate jdbc;

    public OrgRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<Org> list(String tenantId) {
        return jdbc.query(
                "SELECT " + COLUMNS + " FROM sys_org WHERE tenant_id = ? ORDER BY path ASC, sort_no ASC",
                (rs, rowNum) -> map(rs), tenantId);
    }

    public Optional<Org> find(String tenantId, String orgId) {
        return jdbc.query(
                "SELECT " + COLUMNS + " FROM sys_org WHERE tenant_id = ? AND org_id = ?",
                (rs, rowNum) -> map(rs), tenantId, orgId).stream().findFirst();
    }

    public Optional<Org> findByCode(String tenantId, String code) {
        return jdbc.query(
                "SELECT " + COLUMNS + " FROM sys_org WHERE tenant_id = ? AND code = ?",
                (rs, rowNum) -> map(rs), tenantId, code).stream().findFirst();
    }

    public Optional<Org> findRoot(String tenantId) {
        return jdbc.query(
                "SELECT " + COLUMNS + " FROM sys_org WHERE tenant_id = ? AND parent_id IS NULL"
                        + " ORDER BY created_at ASC LIMIT 1",
                (rs, rowNum) -> map(rs), tenantId).stream().findFirst();
    }

    /** 根组织缺失时补建，返回根组织 ID；历史数据统一挂到根组织。 */
    @Transactional
    public String ensureRoot(String tenantId) {
        Optional<Org> existing = findRoot(tenantId);
        if (existing.isPresent()) {
            return existing.get().orgId();
        }
        String orgId = rootId(tenantId);
        jdbc.update("""
                INSERT IGNORE INTO sys_org (org_id, tenant_id, parent_id, code, name, path, depth, sort_no, status)
                VALUES (?, ?, NULL, 'ROOT', '集团总部', ?, 1, 0, 'ACTIVE')
                """, orgId, tenantId, "/" + orgId + "/");
        return findRoot(tenantId).map(Org::orgId).orElse(orgId);
    }

    public static String rootId(String tenantId) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(String.valueOf(tenantId).getBytes(StandardCharsets.UTF_8));
            return "org_" + HexFormat.of().formatHex(digest).substring(0, 22);
        } catch (Exception e) {
            throw new IllegalStateException("根组织 ID 计算失败", e);
        }
    }

    /** 本组织及全部下级组织 ID（含已停用节点，历史数据仍可读）。 */
    public List<String> subtreeIds(String tenantId, String orgId) {
        Org org = find(tenantId, orgId).orElse(null);
        if (org == null) {
            return List.of();
        }
        return jdbc.query(
                "SELECT org_id FROM sys_org WHERE tenant_id = ? AND path LIKE ? ESCAPE '!'",
                (rs, rowNum) -> rs.getString(1), tenantId, escapeLike(org.path()) + "%");
    }

    public List<String> grantedOrgIds(String userId) {
        return jdbc.query(
                "SELECT org_id FROM sys_user_org_grant WHERE user_id = ?",
                (rs, rowNum) -> rs.getString(1), userId);
    }

    public void replaceGrants(String userId, List<String> orgIds, String grantedBy) {
        jdbc.update("DELETE FROM sys_user_org_grant WHERE user_id = ?", userId);
        for (String orgId : orgIds) {
            jdbc.update(
                    "INSERT IGNORE INTO sys_user_org_grant (user_id, org_id, granted_by) VALUES (?, ?, ?)",
                    userId, orgId, grantedBy);
        }
    }

    @Transactional
    public Org create(String tenantId, String parentId, String code, String name, int sortNo) {
        Org parent = parentId == null || parentId.isBlank() ? null : find(tenantId, parentId)
                .orElseThrow(() -> new OrgException("上级组织不存在"));
        String orgId = newId();
        String path = (parent == null ? "/" : parent.path()) + orgId + "/";
        int depth = parent == null ? 1 : parent.depth() + 1;
        jdbc.update("""
                INSERT INTO sys_org (org_id, tenant_id, parent_id, code, name, path, depth, sort_no, status)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'ACTIVE')
                """, orgId, tenantId, parent == null ? null : parent.orgId(), code, name, path, depth, sortNo);
        return find(tenantId, orgId).orElseThrow(() -> new IllegalStateException("组织写入后读取失败"));
    }

    @Transactional
    public void update(String tenantId, String orgId, String parentId, String name, int sortNo, String status) {
        Org org = find(tenantId, orgId).orElseThrow(() -> new OrgException("组织不存在"));
        String newParentId = parentId == null || parentId.isBlank() ? null : parentId;
        String currentParent = org.parentId();
        if (!java.util.Objects.equals(currentParent, newParentId)) {
            move(tenantId, org, newParentId);
        }
        jdbc.update(
                "UPDATE sys_org SET name = ?, sort_no = ?, status = ? WHERE tenant_id = ? AND org_id = ?",
                name, sortNo, status, tenantId, orgId);
    }

    private void move(String tenantId, Org org, String newParentId) {
        if (newParentId != null) {
            if (newParentId.equals(org.orgId())) {
                throw new OrgException("不能把组织挂到自己下面");
            }
            Org parent = find(tenantId, newParentId).orElseThrow(() -> new OrgException("上级组织不存在"));
            if (parent.path().startsWith(org.path())) {
                throw new OrgException("不能把组织挂到自己的下级下面");
            }
            String oldPrefix = org.path();
            String newPrefix = parent.path() + org.orgId() + "/";
            int depthDelta = parent.depth() + 1 - org.depth();
            jdbc.update(
                    "UPDATE sys_org SET path = CONCAT(?, SUBSTRING(path, ?)), depth = depth + ?"
                            + " WHERE tenant_id = ? AND path LIKE ? ESCAPE '!'",
                    newPrefix, oldPrefix.length() + 1, depthDelta, tenantId, escapeLike(oldPrefix) + "%");
            jdbc.update("UPDATE sys_org SET parent_id = ? WHERE tenant_id = ? AND org_id = ?",
                    newParentId, tenantId, org.orgId());
        } else {
            String oldPrefix = org.path();
            String newPrefix = "/" + org.orgId() + "/";
            int depthDelta = 1 - org.depth();
            jdbc.update(
                    "UPDATE sys_org SET path = CONCAT(?, SUBSTRING(path, ?)), depth = depth + ?"
                            + " WHERE tenant_id = ? AND path LIKE ? ESCAPE '!'",
                    newPrefix, oldPrefix.length() + 1, depthDelta, tenantId, escapeLike(oldPrefix) + "%");
            jdbc.update("UPDATE sys_org SET parent_id = NULL WHERE tenant_id = ? AND org_id = ?",
                    tenantId, org.orgId());
        }
    }

    @Transactional
    public void delete(String tenantId, String orgId) {
        Org org = find(tenantId, orgId).orElseThrow(() -> new OrgException("组织不存在"));
        if (org.parentId() == null) {
            throw new OrgException("根组织不能删除");
        }
        Long children = jdbc.queryForObject(
                "SELECT COUNT(*) FROM sys_org WHERE tenant_id = ? AND parent_id = ?", Long.class, tenantId, orgId);
        if (children != null && children > 0) {
            throw new OrgException("请先删除下级组织");
        }
        Long users = jdbc.queryForObject(
                "SELECT COUNT(*) FROM sys_user WHERE tenant_id = ? AND org_id = ?", Long.class, tenantId, orgId);
        if (users != null && users > 0) {
            throw new OrgException("仍有 " + users + " 个用户属于该组织，请先调整用户归属");
        }
        jdbc.update("DELETE FROM sys_user_org_grant WHERE org_id = ?", orgId);
        jdbc.update("DELETE FROM sys_org WHERE tenant_id = ? AND org_id = ?", tenantId, orgId);
    }

    public Map<String, String> names(String tenantId) {
        Map<String, String> names = new LinkedHashMap<>();
        for (Org org : list(tenantId)) {
            names.put(org.orgId(), org.name());
        }
        return names;
    }

    public long userCount(String tenantId, String orgId) {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM sys_user WHERE tenant_id = ? AND org_id = ?", Long.class, tenantId, orgId);
        return count == null ? 0 : count;
    }

    /** 按组织分组统计用户数，避免组织列表逐条查询。 */
    public Map<String, Long> userCounts(String tenantId) {
        Map<String, Long> counts = new LinkedHashMap<>();
        jdbc.query(
                "SELECT org_id, COUNT(*) AS cnt FROM sys_user WHERE tenant_id = ? AND org_id IS NOT NULL"
                        + " GROUP BY org_id",
                rs -> {
                    counts.put(rs.getString("org_id"), rs.getLong("cnt"));
                }, tenantId);
        return counts;
    }

    public List<String> tenantIds() {
        List<String> ids = new ArrayList<>();
        ids.addAll(jdbc.query("SELECT DISTINCT tenant_id FROM sys_user",
                (rs, rowNum) -> rs.getString(1)));
        ids.addAll(jdbc.query("SELECT DISTINCT tenant_id FROM bid_project",
                (rs, rowNum) -> rs.getString(1)));
        ids.addAll(jdbc.query("SELECT DISTINCT tenant_id FROM bid_task",
                (rs, rowNum) -> rs.getString(1)));
        return ids.stream().filter(v -> v != null && !v.isBlank()).distinct().toList();
    }

    private static String newId() {
        String hex = java.util.UUID.randomUUID().toString().replace("-", "");
        return "org_" + hex.substring(0, 22);
    }

    private static String escapeLike(String value) {
        return value.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }

    private static Org map(ResultSet rs) throws SQLException {
        java.sql.Timestamp createdAt = rs.getTimestamp("created_at");
        return new Org(
                rs.getString("org_id"),
                rs.getString("tenant_id"),
                rs.getString("parent_id"),
                rs.getString("code"),
                rs.getString("name"),
                rs.getString("path"),
                rs.getInt("depth"),
                rs.getInt("sort_no"),
                rs.getString("status"),
                createdAt == null ? null : createdAt.toLocalDateTime());
    }
}
