package com.inloe.poc.bid;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 导出产物登记：内容进对象存储，表里只留句柄与校验值；列表出参不暴露 storage_key。
 * summary 列只有 512 字节，调用方只放紧凑计数，不放主题矩阵明细。
 */
@Repository
public class BidArtifactStore {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public BidArtifactStore(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    public void insert(String artifactId, String tenantId, String projectId, String kind, String name,
            String storageKey, String sha256, long sizeBytes, Map<String, Object> summary, String createdBy) {
        jdbc.update(
                "INSERT INTO bid_artifact (artifact_id, tenant_id, project_id, kind, name, storage_key,"
                        + " sha256, size_bytes, summary, created_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                artifactId, tenantId, projectId, kind, cut(name, 255), storageKey, sha256, sizeBytes,
                summaryJson(summary), cut(createdBy, 64));
    }

    public List<Map<String, Object>> list(String tenantId, String projectId, String kind, int limit) {
        boolean byKind = kind != null && !kind.isBlank();
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        args.add(projectId);
        if (byKind) {
            args.add(kind);
        }
        args.add(limit);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT artifact_id, project_id, kind, name, sha256, size_bytes, summary, created_at"
                        + " FROM bid_artifact WHERE tenant_id = ? AND project_id = ?"
                        + (byKind ? " AND kind = ?" : "")
                        + " ORDER BY created_at DESC, artifact_id DESC LIMIT ?",
                args.toArray());
        List<Map<String, Object>> artifacts = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            String id = (String) row.get("artifact_id");
            item.put("artifactId", id);
            item.put("projectId", row.get("project_id"));
            item.put("kind", row.get("kind"));
            item.put("name", row.get("name"));
            item.put("sha256", row.get("sha256"));
            item.put("sizeBytes", row.get("size_bytes"));
            item.put("summary", readSummary((String) row.get("summary")));
            item.put("createdAt", row.get("created_at"));
            item.put("download", "/api/bid/artifacts/" + id);
            artifacts.add(item);
        }
        return artifacts;
    }

    public Optional<Map<String, Object>> find(String tenantId, String projectId, String artifactId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT artifact_id, project_id, kind, name, storage_key, sha256, size_bytes, summary, created_at"
                        + " FROM bid_artifact WHERE tenant_id = ? AND project_id = ? AND artifact_id = ?",
                tenantId, projectId, artifactId);
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        Map<String, Object> row = rows.get(0);
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("artifactId", row.get("artifact_id"));
        item.put("projectId", row.get("project_id"));
        item.put("kind", row.get("kind"));
        item.put("name", row.get("name"));
        item.put("storageKey", row.get("storage_key"));
        item.put("sha256", row.get("sha256"));
        item.put("sizeBytes", row.get("size_bytes"));
        item.put("summary", readSummary((String) row.get("summary")));
        item.put("createdAt", row.get("created_at"));
        return Optional.of(item);
    }

    private Map<String, Object> readSummary(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, MAP_TYPE);
        } catch (JsonProcessingException e) {
            return Map.of();
        }
    }

    private String summaryJson(Map<String, Object> summary) {
        if (summary == null || summary.isEmpty()) {
            return null;
        }
        try {
            return cut(objectMapper.writeValueAsString(summary), 512);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("产物摘要序列化失败", e);
        }
    }

    static String newId() {
        String hex = UUID.randomUUID().toString().replace("-", "");
        return "art_" + hex.substring(0, 22);
    }

    private static String cut(String text, int max) {
        return text != null && text.length() > max ? text.substring(0, max) : text;
    }
}
