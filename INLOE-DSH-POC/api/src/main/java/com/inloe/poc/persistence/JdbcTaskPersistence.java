package com.inloe.poc.persistence;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.inloe.poc.config.GatewayProperties;
import com.inloe.poc.web.ApiDtos;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 任务/事件/审批/审计的 MySQL 投影。
 * 写入以网关回传为准，事件由 SSE 流持续落库，重复事件用 INSERT IGNORE 去重。
 */
@Repository
public class JdbcTaskPersistence implements TaskPersistence {

    private static final Logger log = LoggerFactory.getLogger(JdbcTaskPersistence.class);

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final GatewayProperties props;

    public JdbcTaskPersistence(JdbcTemplate jdbc, ObjectMapper mapper, GatewayProperties props) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.props = props;
    }

    @Override
    public void recordTask(ApiDtos.CreateTaskRequest request, Map<String, Object> gatewayResponse,
            String createdBy, String orgId) {
        String tenantId = request.tenantId() != null ? request.tenantId() : props.tenantId();
        boolean approvalRequired = request.context() != null && Boolean.TRUE.equals(request.context().approvalRequired());
        String checklistProfileId = request.context() == null ? null : request.context().checklistProfileId();
        Integer checklistVersion = request.context() == null ? null : request.context().checklistVersion();
        jdbc.update(
                """
                INSERT INTO bid_task
                  (task_id, tenant_id, project_id, org_id, agent_id, task_type, client_request_id, created_by,
                   state, approval_required, checklist_profile_id, checklist_version, input_digest, request_json)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE
                  state = VALUES(state),
                  state_changed_at = CURRENT_TIMESTAMP(3),
                  approval_required = VALUES(approval_required)
                """,
                String.valueOf(gatewayResponse.get("taskId")),
                tenantId,
                request.projectId(),
                orgId,
                request.agentProfile(),
                request.taskType(),
                request.clientRequestId(),
                createdBy,
                text(gatewayResponse.get("state"), "QUEUED"),
                approvalRequired ? 1 : 0,
                checklistProfileId,
                checklistVersion,
                sha256(request),
                jsonOrNull(request));
    }

    @Override
    public Optional<TaskAccess> findTaskAccess(String taskId) {
        return jdbc.query(
                "SELECT tenant_id, project_id, created_by, org_id FROM bid_task WHERE task_id = ?",
                (rs, rowNum) -> new TaskAccess(
                        rs.getString("tenant_id"),
                        rs.getString("project_id"),
                        rs.getString("created_by"),
                        rs.getString("org_id")),
                taskId).stream().findFirst();
    }

    @Override
    public Map<String, String> taskOrgIds(java.util.Collection<String> taskIds) {
        if (taskIds == null || taskIds.isEmpty()) {
            return Map.of();
        }
        List<String> ids = taskIds.stream().filter(v -> v != null && !v.isBlank()).distinct().toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<String, String> result = new java.util.HashMap<>();
        jdbc.query("SELECT task_id, org_id FROM bid_task WHERE task_id IN ("
                        + String.join(",", Collections.nCopies(ids.size(), "?")) + ")",
                (org.springframework.jdbc.core.RowCallbackHandler) rs ->
                        result.put(rs.getString("task_id"), rs.getString("org_id")),
                ids.toArray());
        return result;
    }

    @Override
    public Optional<TaskProjection> findTask(String taskId) {
        List<TaskProjection> rows = jdbc.query("""
                SELECT t.task_id, t.project_id, t.task_type, t.agent_id, t.state,
                       t.state_changed_at, t.approval_required, t.error_code, t.result_json,
                       t.result_schema_version,
                       (SELECT COUNT(*) FROM bid_task_event e
                         WHERE e.task_id = t.task_id AND e.type = 'TOOL_CALL_STARTED') AS tool_call_count
                FROM bid_task t WHERE t.task_id = ?
                """,
                (rs, rowNum) -> new TaskProjection(
                        rs.getString("task_id"),
                        rs.getString("project_id"),
                        rs.getString("task_type"),
                        rs.getString("agent_id"),
                        rs.getString("state"),
                        rs.getTimestamp("state_changed_at").toInstant(),
                        rs.getBoolean("approval_required"),
                        rs.getString("error_code"),
                        parseJsonMap(rs.getString("result_json")),
                        rs.getInt("tool_call_count"),
                        rs.getInt("result_schema_version")),
                taskId);
        return rows.stream().findFirst();
    }

    @Override
    public Optional<ApiDtos.CreateTaskRequest> findTaskRequest(String taskId) {
        List<String> rows = jdbc.query(
                "SELECT request_json FROM bid_task WHERE task_id = ?",
                (rs, rowNum) -> rs.getString("request_json"),
                taskId);
        if (rows.isEmpty() || rows.get(0) == null || rows.get(0).isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.ofNullable(mapper.readValue(rows.get(0), ApiDtos.CreateTaskRequest.class));
        } catch (JsonProcessingException e) {
            log.warn("parse stored request of task {} failed: {}", taskId, e.getMessage());
            return Optional.empty();
        }
    }

    @Override
    public List<TaskEventRecord> recentEvents(String taskId, int limit) {
        List<TaskEventRecord> rows = new ArrayList<>(jdbc.query("""
                SELECT event_id, seq, type, payload, at FROM bid_task_event
                WHERE task_id = ? ORDER BY seq DESC LIMIT ?
                """,
                (rs, rowNum) -> new TaskEventRecord(
                        rs.getString("event_id"),
                        rs.getInt("seq"),
                        rs.getString("type"),
                        parseJsonMap(rs.getString("payload")),
                        rs.getTimestamp("at").toInstant()),
                taskId, limit));
        Collections.reverse(rows);
        return rows;
    }

    @Override
    public List<ReviewRecord> resolvedReviews(String taskId) {
        return jdbc.query("""
                SELECT review_id, reviewer_id, decision, reason, at FROM bid_review
                WHERE task_id = ? ORDER BY at ASC, review_id ASC
                """,
                (rs, rowNum) -> new ReviewRecord(
                        rs.getString("review_id"),
                        rs.getString("reviewer_id"),
                        rs.getString("decision"),
                        rs.getString("reason"),
                        rs.getTimestamp("at").toInstant()),
                taskId);
    }

    @Override
    public List<TaskSummary> listTasks(String tenantId, String projectId, String createdBy, int limit) {
        return queryTasks(new TaskQuery(
                tenantId, projectId, createdBy, List.of(), null, null, null, 1, limit)).items();
    }

    @Override
    public TaskPage queryTasks(TaskQuery query) {
        StringBuilder where = new StringBuilder(" WHERE t.tenant_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(query.tenantId());
        if (query.projectId() != null) {
            where.append(" AND t.project_id = ?");
            args.add(query.projectId());
        }
        if (query.createdBy() != null) {
            where.append(" AND t.created_by = ?");
            args.add(query.createdBy());
        }
        if (query.orgIds() != null) {
            if (query.orgIds().isEmpty()) {
                where.append(" AND 1 = 0");
            } else {
                where.append(" AND t.org_id IN (")
                        .append(String.join(",", Collections.nCopies(query.orgIds().size(), "?")))
                        .append(")");
                args.addAll(query.orgIds());
            }
        }
        if (query.states() != null && !query.states().isEmpty()) {
            where.append(" AND t.state IN (")
                    .append(String.join(",", Collections.nCopies(query.states().size(), "?")))
                    .append(")");
            args.addAll(query.states());
        }
        if (query.from() != null) {
            where.append(" AND t.created_at >= ?");
            args.add(Timestamp.valueOf(query.from().atStartOfDay()));
        }
        if (query.to() != null) {
            where.append(" AND t.created_at < ?");
            args.add(Timestamp.valueOf(query.to().plusDays(1).atStartOfDay()));
        }
        if (query.taskIdPrefix() != null) {
            where.append(" AND t.task_id LIKE ? ESCAPE '!'");
            args.add(escapeLike(query.taskIdPrefix()) + "%");
        }

        Long total = jdbc.queryForObject(
                "SELECT COUNT(*) FROM bid_task t" + where, Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(query.size());
        pageArgs.add(query.offset());
        List<TaskSummary> items = jdbc.query("""
                SELECT t.task_id, t.project_id, t.task_type, t.agent_id, t.state,
                       DATE_FORMAT(t.state_changed_at, '%Y-%m-%d %H:%i:%s') AS state_changed_at,
                       t.error_code, t.approval_required, (t.result_json IS NOT NULL) AS result_available,
                       DATE_FORMAT(t.created_at, '%Y-%m-%d %H:%i') AS created_at,
                       u.username AS creator
                FROM bid_task t
                LEFT JOIN sys_user u ON u.user_id = t.created_by
                """ + where + " ORDER BY t.created_at DESC, t.task_id DESC LIMIT ? OFFSET ?",
                (rs, rowNum) -> mapSummary(rs), pageArgs.toArray());

        long count = total == null ? 0 : total;
        return new TaskPage(items, query.page(), query.size(), count,
                (long) query.offset() + items.size() < count);
    }

    private static TaskSummary mapSummary(ResultSet rs) throws SQLException {
        return new TaskSummary(
                rs.getString("task_id"),
                rs.getString("project_id"),
                rs.getString("task_type"),
                rs.getString("agent_id"),
                rs.getString("state"),
                rs.getString("state_changed_at"),
                rs.getString("error_code"),
                rs.getBoolean("approval_required"),
                rs.getBoolean("result_available"),
                rs.getString("created_at"),
                rs.getString("creator"));
    }

    private static String escapeLike(String value) {
        return value.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }

    @Override
    public void syncSnapshot(String taskId, Map<String, Object> snapshot) {
        String state = text(snapshot.get("state"), null);
        if (state == null) {
            return;
        }
        jdbc.update(
                """
                UPDATE bid_task SET
                  state = ?,
                  state_changed_at = COALESCE(?, CURRENT_TIMESTAMP(3)),
                  session_ref = COALESCE(?, session_ref),
                  error_code = ?,
                  approval_required = COALESCE(?, approval_required),
                  result_json = COALESCE(?, result_json),
                  result_schema_version = COALESCE(?, result_schema_version)
                WHERE task_id = ?
                """,
                state,
                timestampOrNull(snapshot.get("stateChangedAt")),
                text(snapshot.get("sessionRef"), null),
                text(snapshot.get("errorCode"), null),
                snapshot.get("approvalRequired") == null ? null : boolInt(snapshot.get("approvalRequired")),
                jsonOrNull(snapshot.get("result")),
                schemaVersionOf(snapshot.get("result")),
                taskId);
    }

    @Override
    public void recordApproval(String tenantId, String taskId, ApiDtos.ApprovalRequest approval, Map<String, Object> snapshot) {
        syncSnapshot(taskId, snapshot);
        String decision = "reject".equalsIgnoreCase(approval.decision()) ? "REJECT" : "APPROVE";
        String reasonCode = "REJECT".equals(decision) ? "REVIEWER_REJECTED" : "QUALIFICATION_REVIEWED";
        jdbc.update(
                """
                INSERT INTO bid_review
                  (review_id, tenant_id, task_id, reviewer_id, decision, reason_code, reason, at)
                VALUES (?, ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP(3))
                """,
                newId("rvw_"),
                tenantId,
                taskId,
                text(approval.reviewerId(), "unknown"),
                decision,
                reasonCode,
                text(approval.reason(), ""));
    }

    @Override
    public void recordCancel(String tenantId, String taskId, Map<String, Object> snapshot) {
        syncSnapshot(taskId, snapshot);
    }

    @Override
    public void recordEvent(String taskId, Map<String, Object> event) {
        Timestamp at = timestamp(event.get("at"));
        Object seq = event.get("seq");
        if (event.get("eventId") == null || !(seq instanceof Number number)) {
            return;
        }
        jdbc.update(
                """
                INSERT IGNORE INTO bid_task_event (event_id, task_id, seq, type, payload, at)
                VALUES (?, ?, ?, ?, ?, ?)
                """,
                text(event.get("eventId"), null),
                taskId,
                number.intValue(),
                text(event.get("type"), null),
                jsonOrNull(event.get("payload")),
                at);

        String type = String.valueOf(event.get("type"));
        Object payload = event.get("payload");
        if ("TASK_STATE_CHANGED".equals(type) && payload instanceof Map<?, ?> p && p.get("to") != null) {
            jdbc.update("UPDATE bid_task SET state = ?, state_changed_at = ? WHERE task_id = ?",
                    String.valueOf(p.get("to")), at, taskId);
        } else if ("RESULT_READY".equals(type)) {
            jdbc.update("UPDATE bid_task SET result_json = ?, result_schema_version = COALESCE(?, result_schema_version) WHERE task_id = ?",
                    jsonOrNull(payload), schemaVersionOf(payload), taskId);
        } else if ("ERROR_RAISED".equals(type) && payload instanceof Map<?, ?> p) {
            jdbc.update("UPDATE bid_task SET error_code = ? WHERE task_id = ?", text(p.get("code"), null), taskId);
        }
    }

    @Override
    public void recordAudit(String tenantId, String actor, String actorType, String action, String object, Map<String, Object> detail) {
        jdbc.update(
                """
                INSERT INTO sys_audit_log
                  (audit_id, tenant_id, actor, actor_type, action, object, detail, at)
                VALUES (?, ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP(3))
                """,
                newId("aud_"),
                tenantId,
                text(actor, "unknown"),
                text(actorType, "HUMAN"),
                action,
                object,
                jsonOrNull(AuditRedactor.redactAndTruncate(detail)));
    }

    @Override
    public AuditPage queryAudit(AuditQuery query) {
        StringBuilder where = new StringBuilder(" WHERE tenant_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(query.tenantId());
        if (query.actor() != null) {
            where.append(" AND actor = ?");
            args.add(query.actor());
        }
        if (query.action() != null) {
            where.append(" AND action = ?");
            args.add(query.action());
        }
        if (query.object() != null) {
            where.append(" AND object = ?");
            args.add(query.object());
        }
        if (query.from() != null) {
            where.append(" AND at >= ?");
            args.add(Timestamp.valueOf(query.from().atStartOfDay()));
        }
        if (query.to() != null) {
            where.append(" AND at < ?");
            args.add(Timestamp.valueOf(query.to().plusDays(1).atStartOfDay()));
        }

        Long total = jdbc.queryForObject(
                "SELECT COUNT(*) FROM sys_audit_log" + where, Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(query.size());
        pageArgs.add(query.offset());
        List<AuditEntry> items = jdbc.query(
                "SELECT audit_id, actor, actor_type, action, object, detail, at FROM sys_audit_log"
                        + where + " ORDER BY at DESC, audit_id DESC LIMIT ? OFFSET ?",
                (rs, rowNum) -> new AuditEntry(
                        rs.getString("audit_id"),
                        rs.getString("actor"),
                        rs.getString("actor_type"),
                        rs.getString("action"),
                        rs.getString("object"),
                        parseDetail(rs.getString("detail")),
                        rs.getTimestamp("at").toInstant()),
                pageArgs.toArray());
        return new AuditPage(items, query.page(), query.size(), total == null ? 0 : total);
    }

    private Map<String, Object> parseDetail(String raw) {
        if (raw == null || raw.isBlank()) {
            return Map.of();
        }
        try {
            return mapper.readValue(raw, new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {});
        } catch (JsonProcessingException e) {
            log.warn("audit detail is not a JSON object, dropped", e);
            return Map.of();
        }
    }

    private Map<String, Object> parseJsonMap(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return mapper.readValue(raw, new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {});
        } catch (JsonProcessingException e) {
            log.warn("projected json is not an object, dropped", e);
            return null;
        }
    }

    private static Timestamp timestampOrNull(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return Timestamp.from(Instant.parse(String.valueOf(value)));
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    /**
     * 从结果 JSON 的 schemaVersion（如 tender-analysis/v1）解析主版本号；缺省时返回 null 走列默认值。
     */
    private static Integer schemaVersionOf(Object result) {
        if (!(result instanceof Map<?, ?> map) || !(map.get("schemaVersion") instanceof String value)) {
            return null;
        }
        String trimmed = value.trim();
        int v = trimmed.lastIndexOf('v');
        if (v < 0) {
            return null;
        }
        try {
            return Integer.parseInt(trimmed.substring(v + 1));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String newId(String prefix) {
        String hex = UUID.randomUUID().toString().replace("-", "");
        return prefix + hex.substring(0, 26 - prefix.length());
    }

    private String sha256(Object value) {
        try {
            byte[] bytes = mapper.writeValueAsBytes(value);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception e) {
            log.warn("input digest failed", e);
            return null;
        }
    }

    private String jsonOrNull(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            log.warn("json serialization failed", e);
            return null;
        }
    }

    private static Timestamp timestamp(Object value) {
        if (value == null) {
            return new Timestamp(System.currentTimeMillis());
        }
        try {
            return Timestamp.from(Instant.parse(String.valueOf(value)));
        } catch (DateTimeParseException e) {
            return new Timestamp(System.currentTimeMillis());
        }
    }

    private static String text(Object value, String fallback) {
        if (value == null) {
            return fallback;
        }
        String s = String.valueOf(value);
        return s.isBlank() ? fallback : s;
    }

    private static int boolInt(Object value) {
        return Boolean.TRUE.equals(value) ? 1 : 0;
    }
}
