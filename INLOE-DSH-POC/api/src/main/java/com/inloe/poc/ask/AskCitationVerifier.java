package com.inloe.poc.ask;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 引用回验：条款/结论/文档必须在本租户本项目真实存在，数仓/知识库引用校验 trace_id/chunkId 形状，
 * 本体词条引用必须存在于招采本体清单。不删除未回验引用，而是逐条标 verified，由前端明示。
 */
@Component
public class AskCitationVerifier {

    private static final Pattern TRACE_ID = Pattern.compile("[A-Za-z0-9_-]{8,64}");
    private static final Pattern KB_CHUNK_ID = Pattern.compile("[A-Za-z0-9_-]{8,64}");
    private static final Pattern ONTOLOGY_ID = Pattern.compile("(?:term|constraint|mapping|relation|evidence)-[a-z0-9][a-z0-9_-]*");
    private static final Set<String> ONTOLOGY_ENTRY_IDS = loadOntologyEntryIds();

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
            case "knowledge" -> ONTOLOGY_ID.matcher(id).matches()
                    ? ONTOLOGY_ENTRY_IDS.contains(id)
                    : KB_CHUNK_ID.matcher(id).matches();
            default -> false;
        };
    }

    static Set<String> ontologyEntryIds() {
        return ONTOLOGY_ENTRY_IDS;
    }

    private static Set<String> loadOntologyEntryIds() {
        try (InputStream in = AskCitationVerifier.class.getResourceAsStream("/ontology/procurement-ontology.json")) {
            if (in == null) {
                throw new IllegalStateException("缺少招采本体资源 /ontology/procurement-ontology.json");
            }
            JsonNode entries = new ObjectMapper().readTree(in).path("entries");
            if (!entries.isArray()) {
                throw new IllegalStateException("招采本体资源缺少 entries 列表");
            }
            Set<String> ids = new HashSet<>();
            for (JsonNode entry : entries) {
                String id = entry.path("id").asText("").trim();
                if (!id.isEmpty()) {
                    ids.add(id);
                }
            }
            if (ids.isEmpty()) {
                throw new IllegalStateException("招采本体资源条目为空");
            }
            return Set.copyOf(ids);
        } catch (IOException e) {
            throw new IllegalStateException("无法加载招采本体资源", e);
        }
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
