package com.inloe.poc.bid;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * bid_finding 存取（五档结论），逐条对齐 zc bid/store.py 的 finding 口径。
 * 落库层硬校验「满足/不满足必须有可回指证据」：模型不可用或换模型时结论口径仍成立。
 */
@Repository
public class BidFindingStore {

    public static final List<String> VERDICTS = BidConstants.VERDICTS;

    public static final Map<String, String> VERDICT_LABELS = BidConstants.VERDICT_LABELS;

    public static final List<String> SEVERITIES = BidConstants.SEVERITIES;

    public static final Map<String, String> SEVERITY_LABELS = BidConstants.SEVERITY_LABELS;

    public static final List<String> EVIDENCE_LEVELS = BidConstants.EVIDENCE_LEVELS;

    public static final List<String> REVIEW_STATUSES = BidConstants.FINDING_STATUS;

    private final JdbcTemplate jdbc;

    public BidFindingStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 写入一条结论（item 为 camelCase map，字段缺失即 null）；返回 findingId。 */
    public String addFinding(String tenantId, String projectId, Map<String, Object> item) {
        String verdict = str(item.get("verdict"));
        if (!VERDICTS.contains(verdict)) {
            throw new IllegalArgumentException("非法结论档位：" + verdict + "（应为 " + String.join("/", VERDICTS) + "）");
        }
        String evidence = str(item.get("evidence"));
        boolean needsEvidence = "supported".equals(verdict) || "violated".equals(verdict);
        if (needsEvidence && evidence.strip().isEmpty()) {
            throw new IllegalArgumentException(
                    "verdict=" + verdict + " 必须给出 evidence（出处与事实），否则请改用 insufficient");
        }
        if (needsEvidence && blank(item.get("clauseId")) && blank(item.get("sourceHash"))) {
            throw new IllegalArgumentException("verdict=" + verdict + " 必须绑定 clauseId 或 sourceHash，结论不能悬空");
        }
        String level = str(item.get("level"));
        if (!level.isEmpty() && !EVIDENCE_LEVELS.contains(level)) {
            throw new IllegalArgumentException("非法证据等级：" + level + "（应为 " + String.join("/", EVIDENCE_LEVELS) + "）");
        }
        String severity = blank(item.get("severity")) ? "MEDIUM" : str(item.get("severity")).trim().toUpperCase();
        if (!SEVERITIES.contains(severity)) {
            throw new IllegalArgumentException("非法严重度：" + severity + "（应为 " + String.join("/", SEVERITIES) + "）");
        }
        String suggestion = str(item.get("suggestion")).strip();
        if (suggestion.length() > 1024) {
            suggestion = suggestion.substring(0, 1024);
        }
        BigDecimal confidence = confidence(item.get("confidence"));
        String status = blank(item.get("status")) ? "open" : str(item.get("status"));

        String findingId = newFindingId();
        jdbc.update(
                """
                INSERT INTO bid_finding
                  (finding_id, tenant_id, project_id, document_id, clause_id, check_code, subject, verdict,
                   severity, suggestion, level, confidence, evidence, method, rule_ref, limitation,
                   source_hash, chain_id, status, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP(3), CURRENT_TIMESTAMP(3))
                """,
                findingId, tenantId, projectId, item.get("documentId"), item.get("clauseId"),
                item.get("checkCode"), item.get("subject"), verdict, severity,
                suggestion.isEmpty() ? null : suggestion, level.isEmpty() ? null : level,
                confidence, evidence.isEmpty() ? null : evidence, item.get("method"),
                item.get("ruleRef"), item.get("limitation"), item.get("sourceHash"),
                item.get("chainId"), status);
        return findingId;
    }

    /** 批写评判结论：调用方已校验，逐条插入；任何一条失败由事务回滚整批。 */
    public int addFindings(String tenantId, String projectId, List<Map<String, Object>> items) {
        if (items == null) {
            return 0;
        }
        for (Map<String, Object> item : items) {
            addFinding(tenantId, projectId, item);
        }
        return items.size();
    }

    /** 重跑前清机器结论，保留人工碰过的（已复核或有复核人），否则五档分布会翻倍失真。 */
    public int resetFindings(String tenantId, String projectId, String checkCode, String subject,
            boolean includeReviewed) {
        StringBuilder sql = new StringBuilder("DELETE FROM bid_finding WHERE tenant_id = ? AND project_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        args.add(projectId);
        if (!includeReviewed) {
            sql.append(" AND status = 'open' AND (reviewer IS NULL OR reviewer = '')");
        }
        if (checkCode != null && !checkCode.isBlank()) {
            sql.append(" AND check_code = ?");
            args.add(checkCode);
        }
        if (subject != null && !subject.isBlank()) {
            sql.append(" AND subject = ?");
            args.add(subject);
        }
        return jdbc.update(sql.toString(), args.toArray());
    }

    public Optional<Map<String, Object>> find(String tenantId, String projectId, String findingId) {
        return jdbc.queryForList(
                "SELECT finding_id, document_id, clause_id, check_code, subject, verdict, level, confidence,"
                        + " severity, suggestion, evidence, method, rule_ref, limitation, source_hash,"
                        + " chain_id, reviewer, review_note, reviewed_at, status, created_at, updated_at"
                        + " FROM bid_finding WHERE tenant_id = ? AND project_id = ? AND finding_id = ?",
                tenantId, projectId, findingId).stream().findFirst().map(BidFindingStore::map);
    }

    public List<Map<String, Object>> list(String tenantId, String projectId, String checkCode,            String clauseId, String verdict, String chainId, String status, String subject,
            String documentId, int limit) {
        StringBuilder sql = new StringBuilder(
                "SELECT finding_id, document_id, clause_id, check_code, subject, verdict, level, confidence,"
                        + " severity, suggestion, evidence, method, rule_ref, limitation, source_hash,"
                        + " chain_id, reviewer, review_note, reviewed_at, status, created_at, updated_at"
                        + " FROM bid_finding WHERE tenant_id = ? AND project_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        args.add(projectId);
        for (String[] pair : new String[][] {
                {"check_code", checkCode}, {"clause_id", clauseId}, {"verdict", verdict},
                {"chain_id", chainId}, {"status", status}, {"subject", subject},
                {"document_id", documentId}}) {
            if (pair[1] != null && !pair[1].isBlank()) {
                sql.append(" AND ").append(pair[0]).append(" = ?");
                args.add(pair[1]);
            }
        }
        sql.append(" ORDER BY created_at DESC, finding_id LIMIT ?");
        args.add(limit);
        List<Map<String, Object>> rows = jdbc.queryForList(sql.toString(), args.toArray());
        List<Map<String, Object>> out = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            out.add(map(row));
        }
        return out;
    }

    public boolean review(String tenantId, String findingId, String status, String reviewer, String reviewNote) {
        if (!REVIEW_STATUSES.contains(status)) {
            throw new IllegalArgumentException(
                    "非法处理状态：" + status + "（应为 " + String.join("/", REVIEW_STATUSES) + "）");
        }
        int rows = jdbc.update(
                "UPDATE bid_finding SET status = ?, reviewer = COALESCE(?, reviewer),"
                        + " review_note = COALESCE(?, review_note),"
                        + " reviewed_at = IF(? = 'open', reviewed_at, CURRENT_TIMESTAMP(3)),"
                        + " updated_at = CURRENT_TIMESTAMP(3)"
                        + " WHERE tenant_id = ? AND finding_id = ?",
                status, blank(reviewer) ? null : reviewer, blank(reviewNote) ? null : reviewNote,
                status, tenantId, findingId);
        return rows > 0;
    }

    /** 五档分布/状态分布/证据链：not_applicable 不计入 scored_total，避免抬高达成率。 */
    /** 导出用：clause_id → 最新一条结论（同一检查项可能重复登记，历史仍留在表里）。 */
    public Map<String, Map<String, Object>> latestByClause(String tenantId, String projectId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT finding_id, clause_id, check_code, verdict, status, level FROM bid_finding"
                        + " WHERE tenant_id = ? AND project_id = ? AND clause_id IS NOT NULL"
                        + " ORDER BY created_at ASC, finding_id ASC",
                tenantId, projectId);
        Map<String, Map<String, Object>> latest = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("findingId", row.get("finding_id"));
            item.put("checkCode", row.get("check_code"));
            item.put("verdict", row.get("verdict"));
            item.put("status", row.get("status"));
            item.put("level", row.get("level"));
            latest.put((String) row.get("clause_id"), item);
        }
        return latest;
    }

    public Map<String, Object> summary(String tenantId, String projectId) {
        List<Map<String, Object>> verdictRows = jdbc.queryForList(
                "SELECT verdict, COUNT(*) AS n FROM bid_finding WHERE tenant_id = ? AND project_id = ?"
                        + " GROUP BY verdict",
                tenantId, projectId);
        Map<String, Integer> got = new LinkedHashMap<>();
        for (Map<String, Object> row : verdictRows) {
            got.put((String) row.get("verdict"), ((Number) row.get("n")).intValue());
        }
        List<Map<String, Object>> statusRows = jdbc.queryForList(
                "SELECT status, COUNT(*) AS n FROM bid_finding WHERE tenant_id = ? AND project_id = ?"
                        + " GROUP BY status",
                tenantId, projectId);
        Map<String, Integer> statuses = new LinkedHashMap<>();
        for (Map<String, Object> row : statusRows) {
            statuses.put((String) row.get("status"), ((Number) row.get("n")).intValue());
        }
        List<Map<String, Object>> chains = new ArrayList<>();
        for (Map<String, Object> row : jdbc.queryForList(
                "SELECT chain_id, COUNT(*) AS n FROM bid_finding WHERE tenant_id = ? AND project_id = ?"
                        + " AND chain_id IS NOT NULL GROUP BY chain_id HAVING n > 1"
                        + " ORDER BY n DESC LIMIT 20",
                tenantId, projectId)) {
            chains.add(Map.of("chainId", row.get("chain_id"),
                    "findingCount", ((Number) row.get("n")).intValue()));
        }
        int na = got.getOrDefault("not_applicable", 0);
        int total = got.values().stream().mapToInt(Integer::intValue).sum();
        List<Map<String, Object>> byVerdict = new ArrayList<>();
        for (String v : VERDICTS) {
            byVerdict.add(Map.of("verdict", v, "label", VERDICT_LABELS.get(v),
                    "count", got.getOrDefault(v, 0)));
        }
        List<Map<String, Object>> byStatus = new ArrayList<>();
        for (String s : REVIEW_STATUSES) {
            byStatus.add(Map.of("status", s, "count", statuses.getOrDefault(s, 0)));
        }
        Map<String, Integer> severityGot = new LinkedHashMap<>();
        for (Map<String, Object> row : jdbc.queryForList(
                "SELECT severity, COUNT(*) AS n FROM bid_finding WHERE tenant_id = ? AND project_id = ?"
                        + " GROUP BY severity",
                tenantId, projectId)) {
            severityGot.put((String) row.get("severity"), ((Number) row.get("n")).intValue());
        }
        List<Map<String, Object>> bySeverity = new ArrayList<>();
        for (String sev : SEVERITIES) {
            bySeverity.add(Map.of("severity", sev, "label", SEVERITY_LABELS.get(sev),
                    "count", severityGot.getOrDefault(sev, 0)));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("byVerdict", byVerdict);
        result.put("bySeverity", bySeverity);
        result.put("total", total);
        result.put("scoredTotal", total - na);
        result.put("excludedNotApplicable", na);
        result.put("byStatus", byStatus);
        result.put("pendingReview", statuses.getOrDefault("open", 0));
        result.put("chains", chains);
        return result;
    }

    /** 按投标人汇总五档分布：风险与待确认优先，供项目工作台按人分列。 */
    public List<Map<String, Object>> bySubject(String tenantId, String projectId, String checkCode, int limit) {
        StringBuilder sql = new StringBuilder(
                "SELECT subject, verdict, COUNT(*) AS n FROM bid_finding WHERE tenant_id = ? AND project_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        args.add(projectId);
        if (checkCode != null && !checkCode.isBlank()) {
            sql.append(" AND check_code = ?");
            args.add(checkCode);
        }
        sql.append(" GROUP BY subject, verdict ORDER BY subject");
        Map<String, Map<String, Integer>> got = new LinkedHashMap<>();
        for (Map<String, Object> row : jdbc.queryForList(sql.toString(), args.toArray())) {
            String subject = row.get("subject") == null || String.valueOf(row.get("subject")).isEmpty()
                    ? "未填投标人" : (String) row.get("subject");
            got.computeIfAbsent(subject, k -> new LinkedHashMap<>())
                    .put((String) row.get("verdict"), ((Number) row.get("n")).intValue());
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map.Entry<String, Map<String, Integer>> e : got.entrySet()) {
            Map<String, Integer> counts = e.getValue();
            int total = counts.values().stream().mapToInt(Integer::intValue).sum();
            int risk = counts.getOrDefault("violated", 0) + counts.getOrDefault("suspect", 0);
            int pending = counts.getOrDefault("insufficient", 0);
            List<Map<String, Object>> byVerdict = new ArrayList<>();
            for (String v : VERDICTS) {
                byVerdict.add(Map.of("verdict", v, "label", VERDICT_LABELS.get(v),
                        "count", counts.getOrDefault(v, 0)));
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("subject", e.getKey());
            item.put("total", total);
            item.put("byVerdict", byVerdict);
            item.put("risk", risk);
            item.put("pending", pending);
            out.add(item);
        }
        out.sort((a, b) -> {
            int byRisk = Integer.compare((Integer) b.get("risk"), (Integer) a.get("risk"));
            if (byRisk != 0) {
                return byRisk;
            }
            int byPending = Integer.compare((Integer) b.get("pending"), (Integer) a.get("pending"));
            return byPending != 0 ? byPending : ((String) a.get("subject")).compareTo((String) b.get("subject"));
        });
        return out.size() > limit ? new ArrayList<>(out.subList(0, limit)) : out;
    }

    private static Map<String, Object> map(Map<String, Object> row) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("findingId", row.get("finding_id"));
        item.put("documentId", row.get("document_id"));
        item.put("clauseId", row.get("clause_id"));
        item.put("checkCode", row.get("check_code"));
        item.put("subject", row.get("subject"));
        item.put("verdict", row.get("verdict"));
        item.put("verdictLabel", VERDICT_LABELS.getOrDefault(String.valueOf(row.get("verdict")),
                String.valueOf(row.get("verdict"))));
        String severity = row.get("severity") == null ? "MEDIUM" : String.valueOf(row.get("severity"));
        item.put("severity", severity);
        item.put("severityLabel", SEVERITY_LABELS.getOrDefault(severity, severity));
        item.put("suggestion", row.get("suggestion"));
        item.put("level", row.get("level"));
        item.put("confidence", row.get("confidence"));
        item.put("evidence", row.get("evidence"));
        item.put("method", row.get("method"));
        item.put("ruleRef", row.get("rule_ref"));
        item.put("limitation", row.get("limitation"));
        item.put("sourceHash", row.get("source_hash"));
        item.put("chainId", row.get("chain_id"));
        item.put("reviewer", row.get("reviewer"));
        item.put("reviewNote", row.get("review_note"));
        item.put("reviewedAt", row.get("reviewed_at"));
        item.put("status", row.get("status"));
        item.put("createdAt", row.get("created_at"));
        item.put("updatedAt", row.get("updated_at"));
        return item;
    }

    private static BigDecimal confidence(Object value) {
        if (value == null) {
            return null;
        }
        double d = value instanceof Number n ? n.doubleValue() : Double.parseDouble(String.valueOf(value));
        if (d < 0 || d > 1) {
            throw new IllegalArgumentException("confidence 须在 0..1 之间");
        }
        return BigDecimal.valueOf(d);
    }

    private static boolean blank(Object value) {
        return value == null || String.valueOf(value).isBlank();
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static String newFindingId() {
        return "fnd_" + UUID.randomUUID().toString().replace("-", "").substring(0, 22);
    }
}
