package com.inloe.poc.persistence;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.inloe.poc.config.GatewayProperties;
import com.inloe.poc.web.ApiDtos;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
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
    public void recordTask(ApiDtos.CreateTaskRequest request, Map<String, Object> gatewayResponse, String createdBy) {
        String tenantId = request.tenantId() != null ? request.tenantId() : props.tenantId();
        boolean approvalRequired = request.context() != null && Boolean.TRUE.equals(request.context().approvalRequired());
        jdbc.update(
                """
                INSERT INTO bid_task
                  (task_id, tenant_id, project_id, agent_id, task_type, client_request_id, created_by,
                   state, approval_required, input_digest)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE
                  state = VALUES(state),
                  state_changed_at = CURRENT_TIMESTAMP(3),
                  approval_required = VALUES(approval_required)
                """,
                String.valueOf(gatewayResponse.get("taskId")),
                tenantId,
                request.projectId(),
                request.agentProfile(),
                request.taskType(),
                request.clientRequestId(),
                createdBy,
                text(gatewayResponse.get("state"), "QUEUED"),
                approvalRequired ? 1 : 0,
                sha256(request));
    }

    @Override
    public Optional<TaskAccess> findTaskAccess(String taskId) {
        return jdbc.query(
                "SELECT tenant_id, project_id, created_by FROM bid_task WHERE task_id = ?",
                (rs, rowNum) -> new TaskAccess(
                        rs.getString("tenant_id"),
                        rs.getString("project_id"),
                        rs.getString("created_by")),
                taskId).stream().findFirst();
    }

    @Override
    public List<TaskSummary> listTasks(String tenantId, String projectId, String createdBy, int limit) {
        StringBuilder sql = new StringBuilder("""
                SELECT t.task_id, t.project_id, t.task_type, t.state,
                       DATE_FORMAT(t.created_at, '%Y-%m-%d %H:%i') AS created_at,
                       u.username AS creator
                FROM bid_task t
                LEFT JOIN sys_user u ON u.user_id = t.created_by
                WHERE t.tenant_id = ?
                """);
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        if (projectId != null) {
            sql.append(" AND t.project_id = ?");
            args.add(projectId);
        }
        if (createdBy != null) {
            sql.append(" AND t.created_by = ?");
            args.add(createdBy);
        }
        sql.append(" ORDER BY t.created_at DESC LIMIT ?");
        args.add(limit);
        return jdbc.query(sql.toString(), (rs, rowNum) -> new TaskSummary(
                rs.getString("task_id"),
                rs.getString("project_id"),
                rs.getString("task_type"),
                rs.getString("state"),
                rs.getString("created_at"),
                rs.getString("creator")), args.toArray());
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
                  state_changed_at = CURRENT_TIMESTAMP(3),
                  session_ref = COALESCE(?, session_ref),
                  error_code = ?,
                  approval_required = COALESCE(?, approval_required),
                  result_json = COALESCE(?, result_json)
                WHERE task_id = ?
                """,
                state,
                text(snapshot.get("sessionRef"), null),
                text(snapshot.get("errorCode"), null),
                snapshot.get("approvalRequired") == null ? null : boolInt(snapshot.get("approvalRequired")),
                jsonOrNull(snapshot.get("result")),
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
            jdbc.update("UPDATE bid_task SET result_json = ? WHERE task_id = ?", jsonOrNull(payload), taskId);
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
                jsonOrNull(detail));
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
