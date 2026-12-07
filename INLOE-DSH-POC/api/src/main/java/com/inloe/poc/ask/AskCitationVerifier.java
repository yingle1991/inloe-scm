package com.inloe.poc.ask;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 引用回验：条款/结论/文档必须在本租户本项目真实存在，数仓引用只校验 trace_id 形状。
 * 不删除未回验引用，而是逐条标 verified，由前端明示。
 */
@Component
public class AskCitationVerifier {

    private static final Pattern TRACE_ID = Pattern.compile("[A-Za-z0-9_-]{8,64}");

    private final JdbcTemplate jdbc;

    public AskCitationVerifier(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record Result(List<Map<String, Object>> citations, int checked, int verified, int unverified) {
    }

    public Result verify(String tenantId, String projectId, List<Map<String, Object>> citations) {
        List<Map<String, Object>> verifiedList = new ArrayList<>(citations.size());
        int verified = 0;
        for (Map<String, Object> citation : citations) {
            Map<String, Object> copy = new LinkedHashMap<>(citation);
            boolean exists = exists(tenantId, projectId, text(citation.get("kind")), text(citation.get("id")));
            copy.put("verified", exists);
            if (exists) {
                verified += 1;
            }
            verifiedList.add(copy);
        }
        return new Result(verifiedList, verifiedList.size(), verified, verifiedList.size() - verified);
    }

    private boolean exists(String tenantId, String projectId, String kind, String id) {
        if (id == null || id.isBlank()) {
            return false;
        }
        return switch (kind) {
            case "clause" -> count("bid_clause", "clause_id", tenantId, projectId, id) > 0;
            case "finding" -> count("bid_finding", "finding_id", tenantId, projectId, id) > 0;
            case "document" -> count("bid_document", "document_id", tenantId, projectId, id) > 0;
            case "data" -> TRACE_ID.matcher(id).matches();
            default -> false;
        };
    }

    private int count(String table, String idColumn, String tenantId, String projectId, String id) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM " + table + " WHERE " + idColumn + " = ? AND tenant_id = ? AND project_id = ?",
                Integer.class, id, tenantId, projectId);
        return count == null ? 0 : count;
    }

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
