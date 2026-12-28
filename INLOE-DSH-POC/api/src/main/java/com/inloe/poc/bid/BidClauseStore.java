package com.inloe.poc.bid;

import com.inloe.poc.bid.clause.BidClauseDraft;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * bid_clause 存取：归口结果整篇替换、双维索引批量回写、类别/主题汇总。
 * 所有查询带 tenant_id；同一文档重跑先清空，避免补遗后条款翻倍。
 */
@Repository
public class BidClauseStore {

    private static final int MAX_KEYWORDS_CHARS = 512;

    /** AI 分析结果融合出的条款（已带主题索引与定位）。 */
    public record AiClause(String category, String code, String title, String body, String section,
            Integer page, String locator, String sourceHash, String theme, String themeRule, String ruleRef) {
    }

    private final JdbcTemplate jdbc;

    public BidClauseStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public int replaceClauses(String tenantId, String projectId, String documentId,
            List<BidClauseDraft> clauses) {
        // 规则重跑只替换规则/模型条款；人工确认与 AI 分析融合条款保留
        jdbc.update("DELETE FROM bid_clause WHERE tenant_id = ? AND project_id = ? AND document_id = ?"
                + " AND method NOT IN ('manual', 'ai_analysis')", tenantId, projectId, documentId);
        if (clauses == null || clauses.isEmpty()) {
            return 0;
        }
        Integer maxSeq = jdbc.queryForObject(
                "SELECT COALESCE(MAX(seq), -1) FROM bid_clause WHERE tenant_id = ? AND project_id = ?"
                        + " AND document_id = ? AND method IN ('manual', 'ai_analysis')",
                Integer.class, tenantId, projectId, documentId);
        int seqBase = (maxSeq == null ? -1 : maxSeq) + 1;
        List<Object[]> batch = new ArrayList<>(clauses.size());
        for (int i = 0; i < clauses.size(); i++) {
            BidClauseDraft clause = clauses.get(i);
            batch.add(new Object[] {
                    newClauseId(),
                    tenantId,
                    projectId,
                    documentId,
                    clause.category(),
                    clause.code(),
                    clause.title(),
                    clause.body(),
                    clause.chapter(),
                    clause.section(),
                    clause.page(),
                    clause.locator(),
                    clause.sourceHash(),
                    keywords(clause.keywords()),
                    clause.enabled() ? 1 : 0,
                    seqBase + i,
                    clause.method(),
                    clause.ruleRef()
            });
        }
        jdbc.batchUpdate(
                """
                INSERT INTO bid_clause
                  (clause_id, tenant_id, project_id, document_id, category, code, title, body,
                   chapter, section, page, locator, source_hash, keywords, enabled, seq, method, rule_ref)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                batch);
        return batch.size();
    }

    /**
     * AI 分析结果融合：整篇替换该文件的 ai_analysis 条款，保留人工调整过的条款（按 source_hash 去重）。
     * 主题与 index 时间在写入时直接落库，条款分布无需再次手工重建索引。
     */
    @Transactional
    public int replaceAiClauses(String tenantId, String projectId, String documentId,
            List<AiClause> clauses) {
        java.util.Set<String> manualHashes = new java.util.HashSet<>(jdbc.queryForList(
                "SELECT source_hash FROM bid_clause WHERE tenant_id = ? AND project_id = ?"
                        + " AND document_id = ? AND method = 'manual' AND source_hash IS NOT NULL",
                String.class, tenantId, projectId, documentId));
        jdbc.update("DELETE FROM bid_clause WHERE tenant_id = ? AND project_id = ? AND document_id = ?"
                + " AND method = 'ai_analysis'", tenantId, projectId, documentId);
        if (clauses == null || clauses.isEmpty()) {
            return 0;
        }
        Integer maxSeq = jdbc.queryForObject(
                "SELECT COALESCE(MAX(seq), -1) FROM bid_clause WHERE tenant_id = ? AND project_id = ?"
                        + " AND document_id = ?",
                Integer.class, tenantId, projectId, documentId);
        int seq = (maxSeq == null ? -1 : maxSeq) + 1;
        List<Object[]> batch = new ArrayList<>(clauses.size());
        for (AiClause clause : clauses) {
            if (manualHashes.contains(clause.sourceHash())) {
                continue;
            }
            batch.add(new Object[] {
                    newClauseId(),
                    tenantId,
                    projectId,
                    documentId,
                    clause.category(),
                    clause.theme(),
                    clause.code(),
                    clause.title(),
                    clause.body(),
                    clause.section(),
                    clause.page(),
                    clause.locator(),
                    clause.sourceHash(),
                    clause.themeRule(),
                    seq++,
                    clause.ruleRef()
            });
        }
        if (batch.isEmpty()) {
            return 0;
        }
        jdbc.batchUpdate(
                """
                INSERT INTO bid_clause
                  (clause_id, tenant_id, project_id, document_id, category, theme, code, title, body,
                   chapter, section, page, locator, source_hash, theme_rule, enabled, seq, method,
                   rule_ref, indexed_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'AI 分析', ?, ?, ?, ?, ?, 1, ?, 'ai_analysis', ?,
                        CURRENT_TIMESTAMP(3))
                """,
                batch);
        return batch.size();
    }

    public List<Map<String, Object>> list(String tenantId, String projectId, String category,
            String theme, String documentId, boolean enabledOnly, int limit, int offset) {
        StringBuilder sql = new StringBuilder(
                "SELECT clause_id, document_id, category, theme, code, title, body, chapter, section,"
                        + " page, locator, source_hash, keywords, theme_rule, enabled, seq, method,"
                        + " rule_ref, indexed_at FROM bid_clause WHERE tenant_id = ? AND project_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        args.add(projectId);
        if (category != null && !category.isBlank()) {
            sql.append(" AND category = ?");
            args.add(category);
        }
        if (theme != null && !theme.isBlank()) {
            sql.append(" AND theme = ?");
            args.add(theme);
        }
        if (documentId != null && !documentId.isBlank()) {
            sql.append(" AND document_id = ?");
            args.add(documentId);
        }
        if (enabledOnly) {
            sql.append(" AND enabled = 1");
        }
        sql.append(" ORDER BY CASE WHEN method = 'ai_analysis' THEN 0 ELSE 1 END, document_id, seq LIMIT ? OFFSET ?");
        args.add(limit);
        args.add(offset);
        List<Map<String, Object>> rows = jdbc.queryForList(sql.toString(), args.toArray());
        List<Map<String, Object>> clauses = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("clauseId", row.get("clause_id"));
            item.put("documentId", row.get("document_id"));
            item.put("category", row.get("category"));
            item.put("theme", row.get("theme"));
            item.put("code", row.get("code"));
            item.put("title", row.get("title"));
            item.put("body", row.get("body"));
            item.put("chapter", row.get("chapter"));
            item.put("section", row.get("section"));
            item.put("page", row.get("page"));
            item.put("locator", row.get("locator"));
            item.put("sourceHash", row.get("source_hash"));
            item.put("keywords", splitKeywords((String) row.get("keywords")));
            item.put("themeRule", row.get("theme_rule"));
            Object enabled = row.get("enabled");
            item.put("enabled", enabled instanceof Boolean b ? b
                    : enabled instanceof Number n && n.intValue() == 1);
            item.put("seq", row.get("seq"));
            item.put("method", row.get("method"));
            item.put("ruleRef", row.get("rule_ref"));
            item.put("indexedAt", row.get("indexed_at"));
            clauses.add(item);
        }
        return clauses;
    }

    /** 人工确认：只允许改归口/主题/启停，method 落 manual 以便重跑归口时不覆盖人工选择。 */
    public boolean update(String tenantId, String clauseId, String category, String theme,
            Boolean enabled) {
        List<String> sets = new ArrayList<>();
        List<Object> args = new ArrayList<>();
        if (category != null) {
            sets.add("category = ?");
            args.add(category);
        }
        if (theme != null) {
            sets.add("theme = ?");
            args.add(theme);
        }
        if (enabled != null) {
            sets.add("enabled = ?");
            args.add(enabled ? 1 : 0);
        }
        sets.add("method = 'manual'");
        args.add(clauseId);
        args.add(tenantId);
        int rows = jdbc.update("UPDATE bid_clause SET " + String.join(", ", sets)
                + " WHERE clause_id = ? AND tenant_id = ?", args.toArray());
        return rows > 0;
    }

    /** 主题索引批量回写：一条 UPDATE 一个事务，千条量级不逐条往返。 */
    @Transactional
    public int setIndex(String tenantId, List<IndexRow> rows) {
        if (rows == null || rows.isEmpty()) {
            return 0;
        }
        List<Object[]> batch = new ArrayList<>(rows.size());
        for (IndexRow row : rows) {
            batch.add(new Object[] {row.theme(), row.themeRule(), row.clauseId(), tenantId});
        }
        jdbc.batchUpdate("UPDATE bid_clause SET theme = ?, theme_rule = ?, indexed_at = CURRENT_TIMESTAMP(3)"
                + " WHERE clause_id = ? AND tenant_id = ?", batch);
        return batch.size();
    }

    public int countMethod(String tenantId, String projectId, String documentId, String method) {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM bid_clause WHERE tenant_id = ? AND project_id = ?"
                        + " AND document_id = ? AND method = ?",
                Long.class, tenantId, projectId, documentId, method);
        return count == null ? 0 : count.intValue();
    }

    /** 评判基准：招标/补遗/澄清文件里已启用的条款；投标文件里的条款不是要求，不参与。 */
    public List<Map<String, Object>> listBaseline(String tenantId, String projectId, String category, int limit) {
        boolean byCategory = category != null && !category.isBlank();
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT c.clause_id, c.document_id, c.category, c.theme, c.code, c.title, c.body,"
                        + " c.chapter, c.section, c.page, c.locator, c.source_hash, c.enabled"
                        + " FROM bid_clause c JOIN bid_document d"
                        + " ON d.document_id = c.document_id AND d.tenant_id = c.tenant_id AND d.project_id = c.project_id"
                        + " WHERE c.tenant_id = ? AND c.project_id = ? AND c.enabled = 1"
                        + " AND d.kind IN ('tender', 'addendum', 'clarify')"
                        + (byCategory ? " AND c.category = ?" : "")
                        + " ORDER BY c.document_id, c.seq LIMIT ?",
                byCategory ? new Object[] {tenantId, projectId, category, limit}
                        : new Object[] {tenantId, projectId, limit});
        List<Map<String, Object>> clauses = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("clauseId", row.get("clause_id"));
            item.put("documentId", row.get("document_id"));
            item.put("category", row.get("category"));
            item.put("theme", row.get("theme"));
            item.put("code", row.get("code"));
            item.put("title", row.get("title"));
            item.put("body", row.get("body"));
            item.put("chapter", row.get("chapter"));
            item.put("section", row.get("section"));
            item.put("page", row.get("page"));
            item.put("locator", row.get("locator"));
            item.put("sourceHash", row.get("source_hash"));
            Object enabled = row.get("enabled");
            item.put("enabled", enabled instanceof Boolean b ? b
                    : enabled instanceof Number n && n.intValue() == 1);
            clauses.add(item);
        }
        return clauses;
    }

    /** 结论列表回填条款出处：只取复核要看的字段，正文由调用方截断。 */
    public Map<String, Map<String, Object>> findByIds(String tenantId, String projectId, List<String> clauseIds) {
        if (clauseIds == null || clauseIds.isEmpty()) {
            return Map.of();
        }
        String placeholders = String.join(",", java.util.Collections.nCopies(clauseIds.size(), "?"));
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        args.add(projectId);
        args.addAll(clauseIds);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT clause_id, code, title, body, category, locator FROM bid_clause"
                        + " WHERE tenant_id = ? AND project_id = ? AND clause_id IN (" + placeholders + ")",
                args.toArray());
        Map<String, Map<String, Object>> byId = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("code", row.get("code"));
            item.put("title", row.get("title"));
            item.put("body", row.get("body"));
            item.put("category", row.get("category"));
            item.put("locator", row.get("locator"));
            byId.put((String) row.get("clause_id"), item);
        }
        return byId;
    }

    /** 十类汇总：只数启用条款，声明序返回，缺类补 0（面板要看全十列）。 */
    public List<Map<String, Object>> categorySummary(String tenantId, String projectId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT category, COUNT(*) AS n FROM bid_clause"
                        + " WHERE tenant_id = ? AND project_id = ? AND enabled = 1 GROUP BY category",
                tenantId, projectId);
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            counts.put((String) row.get("category"), ((Number) row.get("n")).intValue());
        }
        List<Map<String, Object>> summary = new ArrayList<>(BidConstants.CATEGORY_CODES.size());
        for (String code : BidConstants.CATEGORY_CODES) {
            summary.add(Map.of(
                    "category", code,
                    "label", BidConstants.CATEGORY_LABELS.get(code),
                    "count", counts.getOrDefault(code, 0)));
        }
        return summary;
    }

    /** 双维矩阵：主题×类别计数，行按主题声明序、列按合计降序，缺格补 0。 */
    public Map<String, Object> themeSummary(String tenantId, String projectId, boolean enabledOnly) {
        String where = " WHERE tenant_id = ? AND project_id = ?" + (enabledOnly ? " AND enabled = 1" : "");
        List<Map<String, Object>> themeRows = jdbc.queryForList(
                "SELECT COALESCE(NULLIF(theme, ''), 'unclassified') AS theme, COUNT(*) AS n"
                        + " FROM bid_clause" + where + " GROUP BY COALESCE(NULLIF(theme, ''), 'unclassified')",
                tenantId, projectId);
        List<Map<String, Object>> cellRows = jdbc.queryForList(
                "SELECT COALESCE(NULLIF(theme, ''), 'unclassified') AS theme, category, COUNT(*) AS n"
                        + " FROM bid_clause" + where
                        + " GROUP BY COALESCE(NULLIF(theme, ''), 'unclassified'), category",
                tenantId, projectId);

        Map<String, Integer> totals = new LinkedHashMap<>();
        for (Map<String, Object> row : themeRows) {
            totals.put((String) row.get("theme"), ((Number) row.get("n")).intValue());
        }
        Map<String, Map<String, Integer>> grid = new LinkedHashMap<>();
        for (Map<String, Object> row : cellRows) {
            grid.computeIfAbsent((String) row.get("theme"), k -> new LinkedHashMap<>())
                    .put((String) row.get("category"), ((Number) row.get("n")).intValue());
        }

        List<Map<String, Object>> categories = new ArrayList<>();
        for (String code : BidConstants.CATEGORY_CODES) {
            int total = 0;
            boolean present = false;
            for (Map<String, Integer> cells : grid.values()) {
                if (cells.containsKey(code)) {
                    present = true;
                    total += cells.get(code);
                }
            }
            if (present) {
                categories.add(Map.of(
                        "category", code,
                        "label", BidConstants.CATEGORY_LABELS.get(code),
                        "total", total));
            }
        }
        categories.sort((a, b) -> Integer.compare((Integer) b.get("total"), (Integer) a.get("total")));

        List<Map<String, Object>> themes = new ArrayList<>();
        for (String theme : BidConstants.THEME_CODES) {
            Integer total = totals.get(theme);
            if (total == null || total == 0) {
                continue;
            }
            Map<String, Object> cells = new LinkedHashMap<>();
            Map<String, Integer> hit = grid.getOrDefault(theme, Map.of());
            for (Map<String, Object> category : categories) {
                String code = (String) category.get("category");
                cells.put(code, hit.getOrDefault(code, 0));
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("theme", theme);
            item.put("label", BidConstants.THEME_LABELS.get(theme));
            item.put("total", total);
            item.put("cells", cells);
            themes.add(item);
        }

        Map<String, Object> matrix = new LinkedHashMap<>();
        matrix.put("themes", themes);
        matrix.put("categories", categories);
        matrix.put("grandTotal", totals.values().stream().mapToInt(Integer::intValue).sum());
        return matrix;
    }

    public record IndexRow(String clauseId, String theme, String themeRule) {
    }

    private static String keywords(List<String> words) {
        if (words == null || words.isEmpty()) {
            return null;
        }
        String joined = String.join(",", words);
        if (joined.length() > MAX_KEYWORDS_CHARS) {
            joined = joined.substring(0, MAX_KEYWORDS_CHARS);
        }
        return joined;
    }

    private static List<String> splitKeywords(String joined) {
        if (joined == null || joined.isBlank()) {
            return List.of();
        }
        return List.of(joined.split(","));
    }

    private static String newClauseId() {
        String hex = UUID.randomUUID().toString().replace("-", "");
        return "clc_" + hex.substring(0, 22);
    }
}
