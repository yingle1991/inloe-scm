package com.inloe.poc.bid.flow;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * bid_eval_flow / bid_eval_flow_event 存取。状态迁移全部带 expectedStatus 条件，
 * 避免取消与确认评分表并发时互相覆盖；state_json 每次整份快照写入。
 */
@Repository
public class BidEvalFlowStore {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public BidEvalFlowStore(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    public void insert(BidEvalFlow flow) {
        jdbc.update(
                """
                INSERT INTO bid_eval_flow
                  (flow_id, tenant_id, project_id, org_id, name, status, current_stage, rubric_status,
                   input_json, state_json, created_by, created_by_role, created_by_name, created_at,
                   updated_at, started_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP(3),
                        CURRENT_TIMESTAMP(3), CURRENT_TIMESTAMP(3))
                """,
                flow.flowId(), flow.tenantId(), flow.projectId(), flow.orgId(), flow.name(),
                flow.status(), flow.currentStage(), flow.rubricStatus(),
                json(flow.input()), json(flow.state()),
                flow.createdBy(), flow.createdByRole(), flow.createdByName());
    }

    public Optional<BidEvalFlow> find(String tenantId, String flowId) {
        List<BidEvalFlow> rows = jdbc.query(
                "SELECT * FROM bid_eval_flow WHERE tenant_id = ? AND flow_id = ?",
                (rs, idx) -> mapRow(rs, true), tenantId, flowId);
        return rows.stream().findFirst();
    }

    public List<BidEvalFlow> list(String tenantId, String projectId, int limit) {
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder("SELECT * FROM bid_eval_flow WHERE tenant_id = ?");
        args.add(tenantId);
        if (projectId != null && !projectId.isBlank()) {
            sql.append(" AND project_id = ?");
            args.add(projectId);
        }
        sql.append(" ORDER BY created_at DESC, flow_id DESC LIMIT ?");
        args.add(limit);
        return jdbc.query(sql.toString(), (rs, idx) -> mapRow(rs, false), args.toArray());
    }

    public String status(String tenantId, String flowId) {
        List<String> rows = jdbc.query(
                "SELECT status FROM bid_eval_flow WHERE tenant_id = ? AND flow_id = ?",
                (rs, idx) -> rs.getString("status"), tenantId, flowId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** 带前置状态条件的状态迁移；返回 false 表示状态已被并发改变（如已取消/已确认）。 */
    public boolean transition(String tenantId, String flowId, String expectedStatus, String newStatus,
            String stage, String rubricStatus, Map<String, Object> state, String errorCode,
            String errorMessage, boolean finished) {
        int rows = jdbc.update(
                """
                UPDATE bid_eval_flow
                   SET status = ?, current_stage = ?, rubric_status = ?, state_json = ?,
                       error_code = ?, error_message = ?,
                       finished_at = CASE WHEN ? = 1 THEN CURRENT_TIMESTAMP(3) ELSE finished_at END
                 WHERE tenant_id = ? AND flow_id = ? AND status = ?
                """,
                newStatus, stage, rubricStatus, json(state), errorCode, cut(errorMessage, 500),
                finished ? 1 : 0, tenantId, flowId, expectedStatus);
        return rows > 0;
    }

    public boolean confirmRubric(String tenantId, String flowId, Map<String, Object> state) {
        int rows = jdbc.update(
                """
                UPDATE bid_eval_flow
                   SET status = 'RUNNING', rubric_status = 'confirmed', state_json = ?,
                       error_code = NULL, error_message = NULL
                 WHERE tenant_id = ? AND flow_id = ? AND status = 'AWAITING_RUBRIC'
                """,
                json(state), tenantId, flowId);
        return rows > 0;
    }

    public boolean cancel(String tenantId, String flowId, String userId) {
        int rows = jdbc.update(
                """
                UPDATE bid_eval_flow
                   SET status = 'CANCELLED', cancelled_by = ?, finished_at = CURRENT_TIMESTAMP(3)
                 WHERE tenant_id = ? AND flow_id = ? AND status IN ('RUNNING', 'AWAITING_RUBRIC')
                """,
                userId, tenantId, flowId);
        return rows > 0;
    }

    public void addEvent(String tenantId, String flowId, String stage, String step,
            String agentProfile, String taskId, String type, String status, String message,
            Map<String, Object> payload) {
        jdbc.update(
                """
                INSERT INTO bid_eval_flow_event
                  (event_id, flow_id, tenant_id, stage, step, agent_profile, task_id, type, status,
                   message, payload, at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP(3))
                """,
                newId("fev_"), flowId, tenantId, cut(stage, 24), cut(step, 64),
                cut(agentProfile, 64), cut(taskId, 26), cut(type, 32), cut(status, 16),
                cut(message, 500), payload == null || payload.isEmpty() ? null : json(payload));
    }

    public List<Map<String, Object>> listEvents(String tenantId, String flowId, int limit) {
        return jdbc.query(
                """
                SELECT * FROM (
                  SELECT event_id, flow_id, stage, step, agent_profile, task_id, type, status,
                         message, payload, at
                    FROM bid_eval_flow_event
                   WHERE tenant_id = ? AND flow_id = ?
                   ORDER BY id DESC LIMIT ?
                ) t ORDER BY at ASC, event_id ASC
                """,
                (rs, idx) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("eventId", rs.getString("event_id"));
                    row.put("stage", rs.getString("stage"));
                    row.put("step", rs.getString("step"));
                    row.put("agentProfile", rs.getString("agent_profile"));
                    row.put("agentLabel", rs.getString("agent_profile") == null ? null
                            : BidEvalFlowDefinition.profileLabel(rs.getString("agent_profile")));
                    row.put("taskId", rs.getString("task_id"));
                    row.put("type", rs.getString("type"));
                    row.put("status", rs.getString("status"));
                    row.put("message", rs.getString("message"));
                    row.put("payload", readMap(rs.getString("payload")));
                    row.put("at", time(rs.getTimestamp("at")));
                    return row;
                },
                tenantId, flowId, limit);
    }

    public List<BidEvalFlowTemplate> listTemplates(String tenantId) {
        return jdbc.query(
                """
                SELECT * FROM bid_eval_flow_template
                 WHERE tenant_id = ?
                 ORDER BY updated_at DESC, template_id DESC LIMIT 100
                """,
                (rs, idx) -> mapTemplateRow(rs), tenantId);
    }

    public Optional<BidEvalFlowTemplate> findTemplate(String tenantId, String templateId) {
        List<BidEvalFlowTemplate> rows = jdbc.query(
                "SELECT * FROM bid_eval_flow_template WHERE tenant_id = ? AND template_id = ?",
                (rs, idx) -> mapTemplateRow(rs), tenantId, templateId);
        return rows.stream().findFirst();
    }

    public void upsertTemplate(BidEvalFlowTemplate tpl) {
        jdbc.update(
                """
                INSERT INTO bid_eval_flow_template
                  (template_id, tenant_id, name, description, config_json,
                   created_by, created_by_name, updated_by, updated_by_name)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE
                  name = VALUES(name), description = VALUES(description), config_json = VALUES(config_json),
                  updated_by = VALUES(updated_by), updated_by_name = VALUES(updated_by_name),
                  updated_at = CURRENT_TIMESTAMP(3)
                """,
                tpl.templateId(), tpl.tenantId(), tpl.name(), tpl.description(), json(tpl.config()),
                tpl.createdBy(), tpl.createdByName(), tpl.updatedBy(), tpl.updatedByName());
    }

    private BidEvalFlowTemplate mapTemplateRow(ResultSet rs) throws SQLException {
        return new BidEvalFlowTemplate(
                rs.getString("template_id"),
                rs.getString("tenant_id"),
                rs.getString("name"),
                rs.getString("description"),
                readMap(rs.getString("config_json")),
                rs.getString("created_by"),
                rs.getString("created_by_name"),
                rs.getString("updated_by"),
                rs.getString("updated_by_name"),
                time(rs.getTimestamp("created_at")),
                time(rs.getTimestamp("updated_at")));
    }

    private BidEvalFlow mapRow(ResultSet rs, boolean includeState) throws SQLException {
        return new BidEvalFlow(
                rs.getString("flow_id"),
                rs.getString("tenant_id"),
                rs.getString("project_id"),
                rs.getString("org_id"),
                rs.getString("name"),
                rs.getString("status"),
                rs.getString("current_stage"),
                rs.getString("rubric_status"),
                readMap(rs.getString("input_json")),
                includeState ? readMap(rs.getString("state_json")) : Map.of(),
                rs.getString("error_code"),
                rs.getString("error_message"),
                rs.getString("created_by"),
                rs.getString("created_by_role"),
                rs.getString("created_by_name"),
                rs.getString("cancelled_by"),
                time(rs.getTimestamp("created_at")),
                time(rs.getTimestamp("updated_at")),
                time(rs.getTimestamp("started_at")),
                time(rs.getTimestamp("finished_at")));
    }

    private Map<String, Object> readMap(String raw) {
        if (raw == null || raw.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            Map<String, Object> value = mapper.readValue(raw, MAP_TYPE);
            return value == null ? new LinkedHashMap<>() : new LinkedHashMap<>(value);
        } catch (JsonProcessingException e) {
            return new LinkedHashMap<>();
        }
    }

    private String json(Map<String, Object> value) {
        try {
            return mapper.writeValueAsString(value == null ? Map.of() : value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("评标流程状态序列化失败", e);
        }
    }

    private static LocalDateTime time(Timestamp ts) {
        return ts == null ? null : ts.toLocalDateTime();
    }

    private static String newId(String prefix) {
        String hex = UUID.randomUUID().toString().replace("-", "");
        return prefix + hex.substring(0, 26 - prefix.length());
    }

    private static String cut(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }
}
