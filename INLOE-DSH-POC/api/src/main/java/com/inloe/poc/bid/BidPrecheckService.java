package com.inloe.poc.bid;

import com.inloe.poc.bid.tools.BidToolException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * 供应商事前审核：统一复用 bid_clause（招标需求底账）与 bid_finding（结论表）；
 * 不新建审核条款表，响应矩阵由「招标条款左连接统一结论」实时派生。
 */
@Service
public class BidPrecheckService {

    private static final int DOC_SCAN_LIMIT = 200;
    private static final int FINDING_SCAN_LIMIT = 5000;
    private static final int BODY_CUT = 300;
    private static final int EVIDENCE_CUT = 360;

    private final BidDocumentRepository documents;
    private final BidClauseStore clauses;
    private final BidFindingStore findings;
    private final BidReviewService reviews;

    public BidPrecheckService(BidDocumentRepository documents, BidClauseStore clauses,
            BidFindingStore findings, BidReviewService reviews) {
        this.documents = documents;
        this.clauses = clauses;
        this.findings = findings;
        this.reviews = reviews;
    }

    /** 运行事前审核：有可解析投标文件时复用 A05 条款响应评判并补严重度/建议，同时生成 P01 文件可用性问题。 */
    public Map<String, Object> run(String tenantId, String projectId, String subject, String category,
            boolean keepReviewed) {
        String clean = subject == null ? "" : subject.strip();
        if (clean.isEmpty()) {
            throw BidToolException.badParam("必须指定投标人（subject）：事前审核按投标人成套投标文件检查");
        }
        List<BidDocumentView> pool = new ArrayList<>();
        for (BidDocumentView d : documents.listBySubject(tenantId, projectId, clean, DOC_SCAN_LIMIT)) {
            if ("bid".equals(d.kind()) || "boq".equals(d.kind())) {
                pool.add(d);
            }
        }
        if (pool.isEmpty()) {
            throw BidToolException.badParam("项目里没有「" + clean + "」的投标文件：先在项目文件上传投标文件/报价清单，"
                    + "subject 填该公司全称");
        }
        boolean anyParsed = pool.stream().anyMatch(d -> "PARSED".equalsIgnoreCase(d.parseStatus()));
        if (anyParsed) {
            Map<String, Object> result = reviews.responseCheck(tenantId, projectId, clean, category, keepReviewed, 1000);
            result.put("subject", clean);
            return result;
        }
        List<Map<String, Object>> docIssues = BidPrecheckPolicy.documentAvailabilityFindings(pool, clean);
        int removed = findings.resetFindings(tenantId, projectId, BidPrecheckPolicy.CHECK_CLAUSE_RESPONSE,
                clean, !keepReviewed);
        removed += findings.resetFindings(tenantId, projectId, BidPrecheckPolicy.CHECK_DOC_AVAILABILITY,
                clean, !keepReviewed);
        findings.addFindings(tenantId, projectId, docIssues);
        List<Map<String, Object>> byVerdict = new ArrayList<>();
        for (String v : BidConstants.VERDICTS) {
            byVerdict.add(Map.of("verdict", v, "label", BidConstants.VERDICT_LABELS.get(v), "count", 0));
        }
        List<Map<String, Object>> docsOut = new ArrayList<>();
        for (BidDocumentView d : pool) {
            docsOut.add(Map.of("documentId", d.documentId(), "name", d.filename(), "kind", d.kind(),
                    "parseStatus", d.parseStatus() == null ? "" : d.parseStatus()));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("subject", clean);
        result.put("documents", docsOut);
        result.put("evidenceBlocks", 0);
        result.put("clausesChecked", 0);
        result.put("byVerdict", byVerdict);
        result.put("bySeverity", BidPrecheckPolicy.bySeverity(docIssues));
        result.put("scored", 0);
        result.put("removedPrevious", removed);
        result.put("documentIssues", docIssues.size());
        result.put("riskItems", List.of());
        result.put("method", BidPrecheckPolicy.METHOD_DOC_AVAILABILITY);
        result.put("hint", "该投标人的投标文件均未解析成功，仅生成 P01 文件可用性问题；解析成功后再重跑 A05 条款响应审核");
        return result;
    }

    /** 响应矩阵：启用招标条款 × 投标人统一结论（A05/P01），无结论条款显示「待检查」。 */
    public Map<String, Object> matrix(String tenantId, String projectId, String subject, int limit) {
        String clean = subject == null ? "" : subject.strip();
        if (clean.isEmpty()) {
            throw BidToolException.badParam("必须指定投标人（subject）才能查看响应矩阵");
        }
        return buildMatrix(tenantId, projectId, clean, limit, true);
    }

    /** 未选择投标人时的条款底账：仅展示启用招标条款，全部为「待检查」，用于识别完成后的事前审核预览。 */
    public Map<String, Object> baselineMatrix(String tenantId, String projectId, int limit) {
        return buildMatrix(tenantId, projectId, "", limit, false);
    }

    private Map<String, Object> buildMatrix(String tenantId, String projectId, String clean, int limit,
            boolean withFindings) {
        int clauseLimit = limit <= 0 ? 1000 : Math.min(limit, 5000);
        List<Map<String, Object>> baseline = clauses.listBaseline(tenantId, projectId, null, clauseLimit);
        List<Map<String, Object>> allFindings = withFindings
                ? findings.list(tenantId, projectId, null, null, null, null, null, clean, null, FINDING_SCAN_LIMIT)
                : List.of();
        Map<String, Map<String, Object>> latestA05 = new LinkedHashMap<>();
        List<Map<String, Object>> docIssues = new ArrayList<>();
        for (Map<String, Object> finding : allFindings) {
            String check = str(finding.get("checkCode"));
            String clauseId = str(finding.get("clauseId"));
            if (BidPrecheckPolicy.CHECK_CLAUSE_RESPONSE.equals(check) && !clauseId.isBlank()) {
                latestA05.putIfAbsent(clauseId, finding);
            } else if (BidPrecheckPolicy.CHECK_DOC_AVAILABILITY.equals(check)) {
                docIssues.add(finding);
            }
        }

        List<Map<String, Object>> rows = new ArrayList<>();
        List<Map<String, Object>> issues = new ArrayList<>(docIssues);
        Map<String, Integer> verdictCounts = new LinkedHashMap<>();
        Map<String, Integer> statusCounts = new LinkedHashMap<>();
        for (Map<String, Object> clause : baseline) {
            String clauseId = str(clause.get("clauseId"));
            String category = str(clause.get("category"));
            Map<String, Object> finding = latestA05.get(clauseId);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("clauseId", clauseId);
            row.put("code", clause.get("code"));
            row.put("title", clauseTitle(clause));
            row.put("body", cut(str(clause.get("body")), BODY_CUT));
            row.put("category", category);
            row.put("categoryLabel", BidConstants.CATEGORY_LABELS.getOrDefault(category, category));
            row.put("theme", clause.get("theme"));
            row.put("themeLabel", BidConstants.THEME_LABELS.getOrDefault(str(clause.get("theme")),
                    str(clause.get("theme"))));
            row.put("locator", clause.get("locator"));
            if (finding == null) {
                row.put("verdict", "");
                row.put("verdictLabel", "待检查");
                row.put("severity", "");
                row.put("severityLabel", "—");
                row.put("status", "pending");
                row.put("statusLabel", "未检查");
                row.put("needsReview", false);
                verdictCounts.merge("pending", 1, Integer::sum);
            } else {
                copyFinding(row, finding);
                String verdict = str(finding.get("verdict"));
                verdictCounts.merge(verdict, 1, Integer::sum);
                String status = str(finding.get("status"));
                statusCounts.merge(status, 1, Integer::sum);
                row.put("needsReview", BidPrecheckPolicy.isIssue(verdict) && "open".equals(status));
                if (BidPrecheckPolicy.isIssue(verdict)) {
                    issues.add(row);
                }
            }
            rows.add(row);
        }
        for (Map<String, Object> finding : docIssues) {
            String status = str(finding.get("status"));
            statusCounts.merge(status, 1, Integer::sum);
        }
        issues.sort(Comparator.comparingInt(row -> severityRank(str(row.get("severity")))));
        List<Map<String, Object>> byVerdict = new ArrayList<>();
        for (String v : BidConstants.VERDICTS) {
            byVerdict.add(Map.of("verdict", v, "label", BidConstants.VERDICT_LABELS.get(v),
                    "count", verdictCounts.getOrDefault(v, 0)));
        }
        byVerdict.add(Map.of("verdict", "pending", "label", "待检查",
                "count", verdictCounts.getOrDefault("pending", 0)));
        List<Map<String, Object>> bySeverity = BidPrecheckPolicy.bySeverity(issues);
        List<Map<String, Object>> byStatus = new ArrayList<>();
        for (String s : BidConstants.FINDING_STATUS) {
            byStatus.add(Map.of("status", s, "count", statusCounts.getOrDefault(s, 0)));
        }
        int checked = baseline.size() - verdictCounts.getOrDefault("pending", 0);
        int totalFindings = latestA05.size() + docIssues.size();
        int pendingReview = 0;
        for (Map<String, Object> f : allFindings) {
            if ("open".equals(str(f.get("status")))) {
                pendingReview++;
            }
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("clausesTotal", baseline.size());
        summary.put("checked", checked);
        summary.put("pending", verdictCounts.getOrDefault("pending", 0));
        summary.put("findingsTotal", totalFindings);
        summary.put("issuesTotal", issues.size());
        summary.put("pendingReview", pendingReview);
        summary.put("documentIssues", docIssues.size());
        summary.put("bySeverity", bySeverity);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("subject", clean);
        result.put("rows", rows);
        result.put("docIssues", docIssues);
        result.put("issues", issues);
        result.put("clausesTotal", baseline.size());
        result.put("checked", checked);
        result.put("pending", verdictCounts.getOrDefault("pending", 0));
        result.put("findingsTotal", totalFindings);
        result.put("issuesTotal", issues.size());
        result.put("pendingReview", pendingReview);
        result.put("byVerdict", byVerdict);
        result.put("bySeverity", bySeverity);
        result.put("byStatus", byStatus);
        result.put("summary", summary);
        result.put("method", withFindings
                ? "统一条款归口底账 × 投标文件证据（A05 条款响应 + P01 文件可用性）"
                : "启用招标条款底账（尚未选择投标人；上传并解析投标文件后运行事前审核生成 A05/P01 结论）");
        return result;
    }

    public Map<String, Object> report(String tenantId, String projectId, String subject, int limit) {
        Map<String, Object> matrix = matrix(tenantId, projectId, subject, limit);
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("subject", subject == null ? "" : subject.strip());
        report.put("projectId", projectId);
        report.put("generatedAt", Instant.now().toString());
        report.put("method", matrix.get("method"));
        report.put("disclaimer", "事前审核结论由规则与文本层证据自动生成，仅供参考；废标否决与最终响应判断须由复核人员确认。");
        report.put("summary", matrix.get("summary"));
        report.put("byVerdict", matrix.get("byVerdict"));
        report.put("bySeverity", matrix.get("bySeverity"));
        report.put("byStatus", matrix.get("byStatus"));
        report.put("rows", matrix.get("rows"));
        report.put("docIssues", matrix.get("docIssues"));
        report.put("issues", matrix.get("issues"));
        return report;
    }

    private static void copyFinding(Map<String, Object> target, Map<String, Object> source) {
        String verdict = str(source.get("verdict"));
        String severity = str(source.get("severity"));
        if (severity.isBlank()) {
            severity = "MEDIUM";
        }
        String status = str(source.get("status"));
        target.put("findingId", source.get("findingId"));
        target.put("checkCode", source.get("checkCode"));
        target.put("verdict", verdict);
        target.put("verdictLabel", BidConstants.VERDICT_LABELS.getOrDefault(verdict, verdict));
        target.put("severity", severity);
        target.put("severityLabel", BidPrecheckPolicy.severityLabel(severity));
        target.put("status", status);
        target.put("statusLabel", statusLabel(status));
        target.put("evidence", cut(str(source.get("evidence")), EVIDENCE_CUT));
        target.put("suggestion", source.get("suggestion"));
        target.put("limitation", source.get("limitation"));
        target.put("documentId", source.get("documentId"));
        target.put("reviewer", source.get("reviewer"));
        target.put("reviewNote", source.get("reviewNote"));
        target.put("createdAt", source.get("createdAt"));
        target.put("updatedAt", source.get("updatedAt"));
    }

    private static String clauseTitle(Map<String, Object> clause) {
        String title = str(clause.get("title")).strip();
        if (!title.isEmpty()) {
            return title;
        }
        return cut(str(clause.get("body")), 80);
    }

    public static String statusLabel(String status) {
        return switch (status == null ? "" : status) {
            case "open" -> "待复核";
            case "confirmed" -> "已确认";
            case "rejected" -> "已驳回";
            case "clarified" -> "已澄清";
            case "pending" -> "未检查";
            default -> status == null ? "" : status;
        };
    }

    private static int severityRank(String severity) {
        int idx = BidConstants.SEVERITIES.indexOf(severity);
        return idx < 0 ? BidConstants.SEVERITIES.size() : idx;
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static String cut(String text, int limit) {
        if (text == null) {
            return "";
        }
        if (text.codePointCount(0, text.length()) <= limit) {
            return text;
        }
        return text.substring(0, text.offsetByCodePoints(0, limit)) + "…";
    }
}
