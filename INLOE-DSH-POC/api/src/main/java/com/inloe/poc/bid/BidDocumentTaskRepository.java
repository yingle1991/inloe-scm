package com.inloe.poc.bid;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 项目文件 AI 分析任务查询：按 document_id 取最新关联任务及其结果。
 */
@Repository
public class BidDocumentTaskRepository {

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public BidDocumentTaskRepository(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    /** 返回 documentId -> 最新完整 AI 分析任务（不含轻量发布前检查任务）。 */
    public Map<String, Map<String, Object>> latestByDocument(String tenantId, String projectId,
            List<String> documentIds) {
        return latestByDocument(tenantId, projectId, documentIds, true);
    }

    /** 返回 documentId -> 最新发布前检查相关任务（兼容旧的 BID_DOCUMENT_ANALYSIS 任务）。 */
    public Map<String, Map<String, Object>> latestForTenderCheck(String tenantId, String projectId,
            List<String> documentIds) {
        return latestByDocument(tenantId, projectId, documentIds, false);
    }

    private Map<String, Map<String, Object>> latestByDocument(String tenantId, String projectId,
            List<String> documentIds, boolean excludeTenderCheck) {
        if (documentIds == null || documentIds.isEmpty()) {
            return Map.of();
        }
        List<String> ids = documentIds.stream().filter(id -> id != null && !id.isBlank()).distinct().toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        args.add(projectId);
        args.addAll(ids);
        List<Map<String, Object>> rows = jdbc.query(
                "SELECT dt.document_id, dt.created_at AS linked_at, t.task_id, t.agent_id, t.state,"
                        + " t.error_code, t.result_json, t.state_changed_at"
                        + " FROM bid_document_task dt"
                        + " JOIN bid_task t ON t.task_id = dt.task_id AND t.tenant_id = dt.tenant_id"
                        + " WHERE dt.tenant_id = ? AND dt.project_id = ?"
                        + " AND dt.document_id IN (" + String.join(",", Collections.nCopies(ids.size(), "?")) + ")"
                        + (excludeTenderCheck
                                ? " AND COALESCE(t.task_type, '') <> 'BID_TENDER_CHECK'"
                                : "")
                        + " ORDER BY dt.created_at DESC, t.created_at DESC",
                (rs, rowNum) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("document_id", rs.getString("document_id"));
                    row.put("task_id", rs.getString("task_id"));
                    row.put("agent_id", rs.getString("agent_id"));
                    row.put("state", rs.getString("state"));
                    row.put("error_code", rs.getString("error_code"));
                    row.put("result_json", rs.getString("result_json"));
                    row.put("state_changed_at", rs.getTimestamp("state_changed_at"));
                    row.put("linked_at", rs.getTimestamp("linked_at"));
                    return row;
                },
                args.toArray());
        Map<String, Map<String, Object>> latest = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            String documentId = String.valueOf(row.get("document_id"));
            if (latest.containsKey(documentId)) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("documentId", documentId);
            item.put("taskId", row.get("task_id"));
            item.put("agentProfile", row.get("agent_id"));
            item.put("state", row.get("state"));
            item.put("errorCode", row.get("error_code"));
            item.put("result", parseResult(row.get("result_json")));
            item.put("stateChangedAt", timeText(row.get("state_changed_at")));
            item.put("createdAt", timeText(row.get("linked_at")));
            latest.put(documentId, item);
        }
        return latest;
    }

    public record CompletedAnalysis(String documentId, String taskId, Map<String, Object> result) {
    }

    /**
     * 每个文件最新一次 COMPLETED 的 AI 分析结果（按关联时间倒序取第一条成功结果）。
     * 供条款归口 / 条款分布与标书撰写事实提取自动融合。
     */
    public List<CompletedAnalysis> latestCompletedAnalysis(String tenantId, String projectId) {
        List<Map<String, Object>> rows = jdbc.query(
                "SELECT dt.document_id, dt.task_id, t.result_json, dt.created_at AS linked_at"
                        + " FROM bid_document_task dt"
                        + " JOIN bid_task t ON t.task_id = dt.task_id AND t.tenant_id = dt.tenant_id"
                        + " WHERE dt.tenant_id = ? AND dt.project_id = ? AND t.state = 'COMPLETED'"
                        + " AND t.result_json IS NOT NULL AND t.result_json <> ''"
                        + " AND (t.task_type = 'BID_DOCUMENT_ANALYSIS'"
                        + " OR (t.agent_id = 'bid-analysis' AND COALESCE(t.task_type, '') <> 'BID_TENDER_CHECK'))"
                        + " ORDER BY dt.created_at DESC, t.created_at DESC",
                (rs, rowNum) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("document_id", rs.getString("document_id"));
                    row.put("task_id", rs.getString("task_id"));
                    row.put("result_json", rs.getString("result_json"));
                    row.put("linked_at", rs.getTimestamp("linked_at"));
                    return row;
                },
                tenantId, projectId);
        Map<String, CompletedAnalysis> latest = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            String documentId = String.valueOf(row.get("document_id"));
            if (documentId.isBlank() || latest.containsKey(documentId)) {
                continue;
            }
            Object parsed = parseResult(row.get("result_json"));
            if (!(parsed instanceof Map<?, ?> map)) {
                continue;
            }
            Map<String, Object> result = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                result.put(String.valueOf(entry.getKey()), entry.getValue());
            }
            if (!result.isEmpty()) {
                latest.put(documentId, new CompletedAnalysis(documentId, String.valueOf(row.get("task_id")), result));
            }
        }
        return new ArrayList<>(latest.values());
    }

    private Object parseResult(Object raw) {
        if (raw == null) {
            return null;
        }
        String json = String.valueOf(raw).trim();
        if (json.isEmpty()) {
            return null;
        }
        try {
            return objectMapper.readValue(json, Object.class);
        } catch (Exception e) {
            return null;
        }
    }

    private static String timeText(Object raw) {
        if (raw instanceof Timestamp ts) {
            return ts.toLocalDateTime().toString();
        }
        return raw == null ? null : String.valueOf(raw);
    }
}
