package com.inloe.poc.annotation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** 企业标注清单存储：草稿条目可编辑，发布后以 JSON 快照冻结版本。 */
@Repository
public class AnnotationStore {

    private static final int MAX_ITEMS = 300;

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public AnnotationStore(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public Map<String, Object> list(String tenantId, String scope, String status, String keyword,
            int page, int size) {
        StringBuilder where = new StringBuilder(" WHERE p.tenant_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        if (scope != null && !scope.isBlank()) {
            where.append(" AND p.scope_level = ?");
            args.add(scope);
        }
        if (status != null && !status.isBlank()) {
            where.append(" AND p.status = ?");
            args.add(status);
        }
        if (keyword != null && !keyword.isBlank()) {
            where.append(" AND p.name LIKE ?");
            args.add("%" + keyword.trim() + "%");
        }
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM bid_annotation_profile p" + where,
                Long.class, args.toArray());
        args.add(size);
        args.add((page - 1) * size);
        List<Map<String, Object>> items = jdbc.query(
                "SELECT p.*, (SELECT COUNT(*) FROM bid_annotation_item i WHERE i.profile_id = p.profile_id)"
                        + " AS draft_count FROM bid_annotation_profile p" + where
                        + " ORDER BY p.updated_at DESC, p.profile_id LIMIT ? OFFSET ?",
                (rs, i) -> profileRow(rs), args.toArray());
        return Map.of("items", items, "total", total == null ? 0 : total, "page", page, "size", size);
    }

    public Map<String, Object> get(String tenantId, String profileId) {
        return requireProfile(tenantId, profileId, false);
    }

    /** 租户默认清单唯一：设置新默认时清掉同租户其他默认标记。 */
    @Transactional
    public Map<String, Object> setDefault(String tenantId, String profileId, boolean isDefault) {
        Map<String, Object> profile = requireProfile(tenantId, profileId, false);
        if (isDefault) {
            if (!"ACTIVE".equals(profile.get("status"))) {
                throw AnnotationException.conflict("只有启用状态的清单可设为默认");
            }
            if (profile.get("currentVersionId") == null) {
                throw AnnotationException.conflict("清单尚未发布，不能设为默认");
            }
            jdbc.update("UPDATE bid_annotation_profile SET is_default = 0 WHERE tenant_id = ?", tenantId);
            jdbc.update("UPDATE bid_annotation_profile SET is_default = 1,"
                    + " updated_at = CURRENT_TIMESTAMP(3) WHERE profile_id = ?", profileId);
        } else {
            jdbc.update("UPDATE bid_annotation_profile SET is_default = 0,"
                    + " updated_at = CURRENT_TIMESTAMP(3) WHERE profile_id = ?", profileId);
        }
        return get(tenantId, profileId);
    }

    public Map<String, Object> detail(String tenantId, String profileId) {
        Map<String, Object> profile = requireProfile(tenantId, profileId, false);
        profile.put("items", items(tenantId, profileId));
        return profile;
    }

    @Transactional
    public Map<String, Object> create(String tenantId, String actor, String name, String scope,
            String description, String copyFromId, BigDecimal minAmount, BigDecimal maxAmount) {
        validateRange(minAmount, maxAmount);
        String id = newId("ann");
        jdbc.update("INSERT INTO bid_annotation_profile (profile_id, tenant_id, name, scope_level,"
                        + " description, min_amount, max_amount, created_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                id, tenantId, name.trim(), scope, description, minAmount, maxAmount, actor);
        if (copyFromId != null && !copyFromId.isBlank()) {
            requireProfile(tenantId, copyFromId, false);
            jdbc.update("INSERT INTO bid_annotation_item (item_id, profile_id, group_name, clause_ref,"
                            + " content, consequence, keywords, enabled, sort_order)"
                            + " SELECT CONCAT('ani_', SUBSTRING(REPLACE(UUID(),'-',''),1,20)), ?,"
                            + " group_name, clause_ref, content, consequence, keywords, enabled, sort_order"
                            + " FROM bid_annotation_item WHERE profile_id = ?",
                    id, copyFromId);
        }
        return get(tenantId, id);
    }

    @Transactional
    public Map<String, Object> updateMeta(String tenantId, String profileId, String name,
            String description, String status) {
        return updateMeta(tenantId, profileId, name, description, status, null, null, false);
    }

    /** PUT 元信息时同时更新金额区间；min/max 均空表示清除区间，status 接口不改区间。 */
    @Transactional
    public Map<String, Object> updateMeta(String tenantId, String profileId, String name,
            String description, String status, BigDecimal minAmount, BigDecimal maxAmount,
            boolean updateRange) {
        requireProfile(tenantId, profileId, false);
        if (updateRange) {
            validateRange(minAmount, maxAmount);
            jdbc.update("UPDATE bid_annotation_profile SET name = COALESCE(?, name),"
                            + " description = COALESCE(?, description), status = COALESCE(?, status),"
                            + " min_amount = ?, max_amount = ?,"
                            + " updated_at = CURRENT_TIMESTAMP(3) WHERE profile_id = ?",
                    blankToNull(name), description, status, minAmount, maxAmount, profileId);
        } else {
            jdbc.update("UPDATE bid_annotation_profile SET name = COALESCE(?, name),"
                            + " description = COALESCE(?, description), status = COALESCE(?, status),"
                            + " updated_at = CURRENT_TIMESTAMP(3) WHERE profile_id = ?",
                    blankToNull(name), description, status, profileId);
        }
        return get(tenantId, profileId);
    }

    public List<Map<String, Object>> items(String tenantId, String profileId) {
        requireProfile(tenantId, profileId, false);
        return jdbc.query("SELECT * FROM bid_annotation_item WHERE profile_id = ?"
                        + " ORDER BY group_name, sort_order, item_id",
                (rs, i) -> itemRow(rs), profileId);
    }

    @Transactional
    public List<Map<String, Object>> replaceItems(String tenantId, String profileId,
            List<AnnotationDtos.Item> items) {
        requireProfile(tenantId, profileId, false);
        if (items == null || items.isEmpty()) {
            throw AnnotationException.badRequest("条目不能为空");
        }
        if (items.size() > MAX_ITEMS) {
            throw AnnotationException.badRequest("条目超过上限 " + MAX_ITEMS);
        }
        List<Object[]> rows = new ArrayList<>(items.size());
        int order = 0;
        for (AnnotationDtos.Item item : items) {
            order += 1;
            rows.add(new Object[] {
                    item.itemId() == null || item.itemId().isBlank() ? newId("ani") : item.itemId(),
                    profileId,
                    item.group().trim(),
                    item.clause(),
                    item.content().trim(),
                    item.consequence(),
                    item.keywords(),
                    item.enabled() == null || item.enabled() ? 1 : 0,
                    item.sortOrder() == null ? order : item.sortOrder(),
            });
        }
        jdbc.update("DELETE FROM bid_annotation_item WHERE profile_id = ?", profileId);
        jdbc.batchUpdate("INSERT INTO bid_annotation_item (item_id, profile_id, group_name, clause_ref,"
                + " content, consequence, keywords, enabled, sort_order)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)", rows);
        jdbc.update("UPDATE bid_annotation_profile SET updated_at = CURRENT_TIMESTAMP(3)"
                + " WHERE profile_id = ?", profileId);
        return items(tenantId, profileId);
    }

    @Transactional
    public Map<String, Object> publish(String tenantId, String profileId, String actor, String changeNote) {
        Map<String, Object> profile = requireProfile(tenantId, profileId, true);
        String scope = String.valueOf(profile.get("scopeLevel"));
        List<Map<String, Object>> all = jdbc.query("SELECT * FROM bid_annotation_item"
                + " WHERE profile_id = ? ORDER BY group_name, sort_order, item_id",
                (rs, i) -> itemRow(rs), profileId);
        List<Map<String, Object>> enabled = all.stream()
                .filter(i -> Boolean.TRUE.equals(i.get("enabled")))
                .toList();
        if (enabled.isEmpty()) {
            throw AnnotationException.badRequest("没有启用的条目，无法发布");
        }
        int versionNo = nextVersionNo(profileId);
        String versionId = newId("anv");
        boolean groupLevel = "GROUP".equals(scope);
        String status = groupLevel ? "REVIEWING" : "PUBLISHED";
        String snapshot = snapshotJson(enabled);
        jdbc.update("INSERT INTO bid_annotation_version (version_id, profile_id, version_no, status,"
                        + " snapshot_json, item_count, change_note, submitted_by, submitted_at,"
                        + " published_by, published_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP(3), ?, ?)",
                versionId, profileId, versionNo, status, snapshot, enabled.size(), changeNote,
                actor, groupLevel ? null : actor, groupLevel ? null : new java.sql.Timestamp(System.currentTimeMillis()));
        if (!groupLevel) {
            jdbc.update("UPDATE bid_annotation_profile SET current_version_id = ?,"
                    + " updated_at = CURRENT_TIMESTAMP(3) WHERE profile_id = ?", versionId, profileId);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("profileId", profileId);
        result.put("version", versionNo);
        result.put("versionId", versionId);
        result.put("status", status);
        result.put("itemCount", enabled.size());
        return result;
    }

    @Transactional
    public Map<String, Object> review(String tenantId, String profileId, int versionNo, String actor,
            boolean approve, String comment) {
        Map<String, Object> profile = requireProfile(tenantId, profileId, true);
        Map<String, Object> version = jdbc.query(
                "SELECT * FROM bid_annotation_version WHERE profile_id = ? AND version_no = ?",
                (rs, i) -> versionRow(rs), profileId, versionNo).stream().findFirst()
                .orElseThrow(() -> AnnotationException.notFound("版本"));
        if (!"REVIEWING".equals(version.get("status"))) {
            throw AnnotationException.conflict("该版本不在待审核状态");
        }
        String status = approve ? "PUBLISHED" : "DRAFT";
        jdbc.update("UPDATE bid_annotation_version SET status = ?, reviewed_by = ?,"
                        + " reviewed_at = CURRENT_TIMESTAMP(3), review_comment = ?,"
                        + " published_by = ?, published_at = ? WHERE version_id = ?",
                status, actor, comment, approve ? actor : null,
                approve ? new java.sql.Timestamp(System.currentTimeMillis()) : null,
                version.get("versionId"));
        if (approve) {
            jdbc.update("UPDATE bid_annotation_profile SET current_version_id = ?,"
                    + " updated_at = CURRENT_TIMESTAMP(3) WHERE profile_id = ?",
                    version.get("versionId"), profileId);
        }
        Map<String, Object> result = new LinkedHashMap<>(version);
        result.put("status", status);
        result.put("reviewedBy", actor);
        result.put("scopeLevel", profile.get("scopeLevel"));
        return result;
    }

    public List<Map<String, Object>> versions(String tenantId, String profileId) {
        requireProfile(tenantId, profileId, false);
        return jdbc.query("SELECT version_id, version_no, status, item_count, change_note,"
                        + " submitted_by, submitted_at, reviewed_by, reviewed_at, published_by,"
                        + " published_at, created_at FROM bid_annotation_version"
                        + " WHERE profile_id = ? ORDER BY version_no DESC",
                (rs, i) -> versionRow(rs), profileId);
    }

    public Map<String, Object> snapshot(String tenantId, String profileId, Integer versionNo) {
        Map<String, Object> version = requireVersion(tenantId, profileId, versionNo);
        version.put("items", readSnapshot(String.valueOf(version.get("versionId"))));
        return version;
    }

    @Transactional
    public List<Map<String, Object>> restore(String tenantId, String profileId, Integer versionNo) {
        Map<String, Object> version = requireVersion(tenantId, profileId, versionNo);
        List<Map<String, Object>> snapshot = readSnapshot(String.valueOf(version.get("versionId")));
        List<AnnotationDtos.Item> items = snapshot.stream()
                .map(row -> new AnnotationDtos.Item(
                        (String) row.get("itemId"),
                        String.valueOf(row.get("group")),
                        (String) row.get("clause"),
                        String.valueOf(row.get("content")),
                        (String) row.get("consequence"),
                        (String) row.get("keywords"),
                        row.get("enabled") == null || Boolean.TRUE.equals(row.get("enabled")),
                        row.get("sortOrder") instanceof Number n ? n.intValue() : null))
                .toList();
        return replaceItems(tenantId, profileId, items);
    }

    /** 导出：指定版本读快照，未指定版本读当前草稿。 */
    public Map<String, Object> export(String tenantId, String profileId, Integer versionNo) {
        Map<String, Object> profile = requireProfile(tenantId, profileId, false);
        if (versionNo != null) {
            Map<String, Object> version = requireVersion(tenantId, profileId, versionNo);
            Map<String, Object> result = new LinkedHashMap<>(version);
            result.put("profileName", profile.get("name"));
            result.put("scopeLevel", profile.get("scopeLevel"));
            result.put("items", readSnapshot(String.valueOf(version.get("versionId"))));
            return result;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("profileId", profileId);
        result.put("profileName", profile.get("name"));
        result.put("scopeLevel", profile.get("scopeLevel"));
        result.put("version", null);
        result.put("status", "DRAFT");
        result.put("items", items(tenantId, profileId));
        return result;
    }

    /**
     * 任务创建时解析清单快照，优先级：显式 profileId > 项目指定 > 企业金额区间 > 租户默认。
     * 显式指定但不可用时返回 null（保持原有失败关闭语义）；区间按左闭右开匹配，金额为空跳过区间层。
     */
    public Map<String, Object> resolveForTask(String tenantId, String projectId, String profileId,
            Integer versionNo, BigDecimal amount) {
        String matchedBy;
        Map<String, Object> profile;
        if (profileId != null && !profileId.isBlank()) {
            matchedBy = "EXPLICIT";
            profile = findExplicitProfile(tenantId, profileId);
            if (profile == null) {
                return null;
            }
        } else {
            profile = projectId == null || projectId.isBlank()
                    ? null : findProjectBindingProfile(tenantId, projectId);
            matchedBy = "PROJECT";
            if (profile == null && amount != null) {
                profile = findRangeProfile(tenantId, amount);
                matchedBy = "ENTERPRISE_RANGE";
            }
            if (profile == null) {
                profile = findDefaultProfile(tenantId);
                matchedBy = "DEFAULT";
            }
        }
        if (profile == null) {
            return null;
        }
        String resolvedId = String.valueOf(profile.get("profileId"));
        Map<String, Object> version;
        try {
            version = requireVersion(tenantId, resolvedId, versionNo);
        } catch (AnnotationException e) {
            if (e.status() == HttpStatus.NOT_FOUND) {
                return null;
            }
            throw e;
        }
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("profileId", resolvedId);
        snapshot.put("version", version.get("version"));
        snapshot.put("matchedBy", matchedBy);
        snapshot.put("items", readSnapshot(String.valueOf(version.get("versionId"))));
        return snapshot;
    }

    private Map<String, Object> findExplicitProfile(String tenantId, String profileId) {
        return jdbc.query("SELECT * FROM bid_annotation_profile WHERE profile_id = ?"
                        + " AND tenant_id = ? AND status = 'ACTIVE'",
                (rs, i) -> profileRow(rs), profileId, tenantId).stream().findFirst().orElse(null);
    }

    private Map<String, Object> findProjectBindingProfile(String tenantId, String projectId) {
        return jdbc.query("SELECT p.* FROM bid_annotation_project_binding b"
                        + " JOIN bid_annotation_profile p ON p.profile_id = b.profile_id"
                        + " AND p.tenant_id = b.tenant_id"
                        + " WHERE b.tenant_id = ? AND b.project_id = ? AND p.status = 'ACTIVE'",
                (rs, i) -> profileRow(rs), tenantId, projectId).stream().findFirst().orElse(null);
    }

    private Map<String, Object> findRangeProfile(String tenantId, BigDecimal amount) {
        return jdbc.query("SELECT * FROM bid_annotation_profile WHERE tenant_id = ?"
                        + " AND status = 'ACTIVE' AND scope_level = 'ENTERPRISE'"
                        + " AND current_version_id IS NOT NULL"
                        + " AND (min_amount IS NOT NULL OR max_amount IS NOT NULL)"
                        + " AND (min_amount IS NULL OR min_amount <= ?)"
                        + " AND (max_amount IS NULL OR max_amount > ?)"
                        + " ORDER BY updated_at DESC, profile_id LIMIT 1",
                (rs, i) -> profileRow(rs), tenantId, amount, amount).stream().findFirst().orElse(null);
    }

    private Map<String, Object> findDefaultProfile(String tenantId) {
        return jdbc.query("SELECT * FROM bid_annotation_profile WHERE tenant_id = ?"
                        + " AND status = 'ACTIVE' AND is_default = 1"
                        + " ORDER BY updated_at DESC LIMIT 1",
                (rs, i) -> profileRow(rs), tenantId).stream().findFirst().orElse(null);
    }

    @Transactional
    public Map<String, Object> setProjectBinding(String tenantId, String projectId, String profileId,
            String actor) {
        Map<String, Object> profile = requireProfile(tenantId, profileId, false);
        if (!"ACTIVE".equals(profile.get("status"))) {
            throw AnnotationException.conflict("只有启用状态的清单可绑定项目");
        }
        if (profile.get("currentVersionId") == null) {
            throw AnnotationException.conflict("清单尚未发布，不能绑定项目");
        }
        jdbc.update("INSERT INTO bid_annotation_project_binding"
                        + " (tenant_id, project_id, profile_id, created_by) VALUES (?, ?, ?, ?)"
                        + " ON DUPLICATE KEY UPDATE profile_id = VALUES(profile_id),"
                        + " updated_at = CURRENT_TIMESTAMP(3)",
                tenantId, projectId, profileId, actor);
        return getProjectBinding(tenantId, projectId);
    }

    public Map<String, Object> getProjectBinding(String tenantId, String projectId) {
        Map<String, Object> binding = jdbc.query(
                "SELECT b.project_id, b.profile_id, b.updated_at, p.name AS profile_name"
                        + " FROM bid_annotation_project_binding b"
                        + " JOIN bid_annotation_profile p ON p.profile_id = b.profile_id"
                        + " AND p.tenant_id = b.tenant_id"
                        + " WHERE b.tenant_id = ? AND b.project_id = ?",
                (rs, i) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("projectId", rs.getString("project_id"));
                    row.put("profileId", rs.getString("profile_id"));
                    row.put("profileName", rs.getString("profile_name"));
                    row.put("updatedAt", rs.getTimestamp("updated_at"));
                    return row;
                }, tenantId, projectId).stream().findFirst().orElse(null);
        if (binding != null) {
            return binding;
        }
        Map<String, Object> empty = new LinkedHashMap<>();
        empty.put("projectId", projectId);
        empty.put("profileId", null);
        empty.put("profileName", null);
        empty.put("updatedAt", null);
        return empty;
    }

    @Transactional
    public Map<String, Object> clearProjectBinding(String tenantId, String projectId) {
        jdbc.update("DELETE FROM bid_annotation_project_binding WHERE tenant_id = ? AND project_id = ?",
                tenantId, projectId);
        return getProjectBinding(tenantId, projectId);
    }

    static boolean amountInRange(BigDecimal amount, BigDecimal minAmount, BigDecimal maxAmount) {
        if (amount == null) {
            return false;
        }
        if (minAmount != null && amount.compareTo(minAmount) < 0) {
            return false;
        }
        return maxAmount == null || amount.compareTo(maxAmount) < 0;
    }

    private static void validateRange(BigDecimal minAmount, BigDecimal maxAmount) {
        if (minAmount != null && minAmount.signum() < 0) {
            throw AnnotationException.badRequest("最低金额不能为负数");
        }
        if (maxAmount != null && maxAmount.signum() < 0) {
            throw AnnotationException.badRequest("最高金额不能为负数");
        }
        if (minAmount != null && maxAmount != null && maxAmount.compareTo(minAmount) <= 0) {
            throw AnnotationException.badRequest("最高金额必须大于最低金额");
        }
    }

    private Map<String, Object> requireVersion(String tenantId, String profileId, Integer versionNo) {
        requireProfile(tenantId, profileId, false);
        return versionNo == null
                ? jdbc.query("SELECT v.* FROM bid_annotation_version v JOIN bid_annotation_profile p"
                                + " ON p.current_version_id = v.version_id WHERE p.profile_id = ?",
                        (rs, i) -> versionRow(rs), profileId).stream().findFirst()
                        .orElseThrow(() -> AnnotationException.notFound("已发布版本"))
                : jdbc.query("SELECT * FROM bid_annotation_version WHERE profile_id = ? AND version_no = ?",
                        (rs, i) -> versionRow(rs), profileId, versionNo).stream().findFirst()
                        .orElseThrow(() -> AnnotationException.notFound("版本"));
    }

    private List<Map<String, Object>> readSnapshot(String versionId) {
        String raw = jdbc.queryForObject("SELECT snapshot_json FROM bid_annotation_version"
                + " WHERE version_id = ?", String.class, versionId);
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        try {
            return json.readValue(raw, new TypeReference<>() {
            });
        } catch (JsonProcessingException e) {
            throw AnnotationException.conflict("版本快照解析失败");
        }
    }

    public List<Map<String, Object>> importItems(String tenantId, String profileId, String content,
            String format) {
        List<AnnotationDtos.Item> parsed = parse(content, format);
        return replaceItems(tenantId, profileId, parsed);
    }

    @Transactional
    public Map<String, Object> createWithItems(String tenantId, String actor, String name,
            String scope, String content, String format, BigDecimal minAmount, BigDecimal maxAmount) {
        Map<String, Object> created = create(tenantId, actor, name, scope, null, null, minAmount, maxAmount);
        replaceItems(tenantId, created.get("profileId").toString(), parse(content, format));
        return detail(tenantId, created.get("profileId").toString());
    }

    private List<AnnotationDtos.Item> parse(String content, String format) {
        List<AnnotationDtos.Item> parsed = "md".equals(format)
                ? AnnotationImportParser.parseMarkdown(content)
                : AnnotationImportParser.parseCsv(content);
        if (parsed.isEmpty()) {
            throw AnnotationException.badRequest("未解析到条目，请检查表头与格式");
        }
        return parsed;
    }

    private Map<String, Object> requireProfile(String tenantId, String profileId, boolean lock) {
        String sql = "SELECT * FROM bid_annotation_profile WHERE profile_id = ? AND tenant_id = ?"
                + (lock ? " FOR UPDATE" : "");
        return jdbc.query(sql, (rs, i) -> profileRow(rs), profileId, tenantId).stream()
                .findFirst()
                .orElseThrow(() -> AnnotationException.notFound("标注清单"));
    }

    private int nextVersionNo(String profileId) {
        Integer max = jdbc.queryForObject("SELECT COALESCE(MAX(version_no), 0)"
                + " FROM bid_annotation_version WHERE profile_id = ?", Integer.class, profileId);
        return (max == null ? 0 : max) + 1;
    }

    private String snapshotJson(List<Map<String, Object>> items) {
        try {
            return json.writeValueAsString(items);
        } catch (JsonProcessingException e) {
            throw AnnotationException.badRequest("条目快照序列化失败");
        }
    }

    private Map<String, Object> profileRow(ResultSet rs) throws SQLException {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("profileId", rs.getString("profile_id"));
        row.put("tenantId", rs.getString("tenant_id"));
        row.put("name", rs.getString("name"));
        row.put("scopeLevel", rs.getString("scope_level"));
        row.put("description", rs.getString("description"));
        row.put("status", rs.getString("status"));
        row.put("isDefault", rs.getBoolean("is_default"));
        row.put("minAmount", rs.getBigDecimal("min_amount"));
        row.put("maxAmount", rs.getBigDecimal("max_amount"));
        row.put("currentVersionId", rs.getString("current_version_id"));
        row.put("createdBy", rs.getString("created_by"));
        row.put("createdAt", rs.getTimestamp("created_at"));
        row.put("updatedAt", rs.getTimestamp("updated_at"));
        try {
            row.put("draftCount", rs.getInt("draft_count"));
        } catch (SQLException ignored) {
            row.put("draftCount", null);
        }
        return row;
    }

    private Map<String, Object> itemRow(ResultSet rs) throws SQLException {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("itemId", rs.getString("item_id"));
        row.put("group", rs.getString("group_name"));
        row.put("clause", rs.getString("clause_ref"));
        row.put("content", rs.getString("content"));
        row.put("consequence", rs.getString("consequence"));
        row.put("keywords", rs.getString("keywords"));
        row.put("enabled", rs.getBoolean("enabled"));
        row.put("sortOrder", rs.getInt("sort_order"));
        return row;
    }

    private Map<String, Object> versionRow(ResultSet rs) throws SQLException {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("versionId", rs.getString("version_id"));
        row.put("version", rs.getInt("version_no"));
        row.put("status", rs.getString("status"));
        row.put("itemCount", rs.getInt("item_count"));
        row.put("changeNote", rs.getString("change_note"));
        row.put("submittedBy", rs.getString("submitted_by"));
        row.put("submittedAt", rs.getTimestamp("submitted_at"));
        row.put("reviewedBy", rs.getString("reviewed_by"));
        row.put("reviewedAt", rs.getTimestamp("reviewed_at"));
        row.put("publishedBy", rs.getString("published_by"));
        row.put("publishedAt", rs.getTimestamp("published_at"));
        row.put("createdAt", rs.getTimestamp("created_at"));
        return row;
    }

    private String newId(String prefix) {
        String hex = UUID.randomUUID().toString().replace("-", "");
        return prefix + "_" + hex.substring(0, 20);
    }

    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
