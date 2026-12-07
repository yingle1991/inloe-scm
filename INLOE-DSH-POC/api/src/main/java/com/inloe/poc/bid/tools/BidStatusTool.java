package com.inloe.poc.bid.tools;

import com.inloe.poc.bid.BidConstants;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 项目招采数据概览（T1 只读）：文档解析、条款归口、结论、产物的分组计数。
 * 单条 UNION ALL 查询按 tenant_id + project_id 收口，避免跨项目串数。
 */
@Component
public class BidStatusTool implements BidTool {

    private static final String SQL = """
            SELECT 'document' AS section, COALESCE(parse_status, status) AS k, COUNT(*) AS cnt
              FROM bid_document WHERE tenant_id = ? AND project_id = ? GROUP BY k
            UNION ALL
            SELECT 'clause', category, COUNT(*) FROM bid_clause
              WHERE tenant_id = ? AND project_id = ? GROUP BY category
            UNION ALL
            SELECT 'finding', verdict, COUNT(*) FROM bid_finding
              WHERE tenant_id = ? AND project_id = ? GROUP BY verdict
            UNION ALL
            SELECT 'artifact', kind, COUNT(*) FROM bid_artifact
              WHERE tenant_id = ? AND project_id = ? GROUP BY kind
            """;

    private final JdbcTemplate jdbc;
    private final BidToolSpec spec;

    public BidStatusTool(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        this.spec = new BidToolSpec("inloe_bid_status", "项目招采数据概览", BidToolLevel.T1,
                "统计项目下文档解析状态、条款十类归口、五档结论与导出产物的数量；用于审查前核对数据就绪度。",
                List.of());
    }

    @Override
    public BidToolSpec spec() {
        return spec;
    }

    @Override
    public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
        String tenantId = context.tenantId();
        String projectId = context.projectId();
        if (projectId == null || projectId.isBlank()) {
            throw BidToolException.badParam("令牌未绑定项目，无法查询项目数据");
        }
        List<Map<String, Object>> rows = jdbc.queryForList(SQL,
                tenantId, projectId, tenantId, projectId, tenantId, projectId, tenantId, projectId);

        Map<String, Map<String, Long>> groups = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            String section = String.valueOf(row.get("section"));
            String key = row.get("k") == null ? "unknown" : String.valueOf(row.get("k"));
            long count = ((Number) row.get("cnt")).longValue();
            groups.computeIfAbsent(section, s -> new LinkedHashMap<>()).merge(key, count, Long::sum);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schemaVersion", BidConstants.SCHEMA_VERSION);
        result.put("tenantId", tenantId);
        result.put("projectId", projectId);
        result.put("documents", section(groups.get("document")));
        result.put("clauses", section(groups.get("clause")));
        result.put("findings", section(groups.get("finding")));
        result.put("artifacts", section(groups.get("artifact")));
        result.put("generatedAt", OffsetDateTime.now().toString());
        return result;
    }

    private static Map<String, Object> section(Map<String, Long> counts) {
        Map<String, Long> by = counts == null ? Map.of() : counts;
        long total = by.values().stream().mapToLong(Long::longValue).sum();
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("total", total);
        map.put("by", by);
        return map;
    }
}
