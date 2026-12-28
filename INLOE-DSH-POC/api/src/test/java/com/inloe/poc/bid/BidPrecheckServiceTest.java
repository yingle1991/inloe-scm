package com.inloe.poc.bid;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.inloe.poc.bid.tools.BidToolException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class BidPrecheckServiceTest {

    private final BidDocumentRepository documents = mock(BidDocumentRepository.class);
    private final BidClauseStore clauses = mock(BidClauseStore.class);
    private final BidFindingStore findings = mock(BidFindingStore.class);
    private final BidReviewService reviews = mock(BidReviewService.class);
    private final BidPrecheckService service = new BidPrecheckService(documents, clauses, findings, reviews);

    @Test
    void runDelegatesToResponseCheckWhenAnyBidDocumentParsed() {
        when(documents.listBySubject("t1", "p1", "北京示例科技有限公司", 200))
                .thenReturn(List.of(doc("doc_1", "bid", "PARSED"), doc("doc_2", "bid", "FAILED")));
        Map<String, Object> checked = new LinkedHashMap<>();
        checked.put("clausesChecked", 3);
        when(reviews.responseCheck("t1", "p1", "北京示例科技有限公司", null, true, 1000))
                .thenReturn(checked);

        Map<String, Object> result = service.run("t1", "p1", " 北京示例科技有限公司 ", null, true);

        assertThat(result).containsEntry("subject", "北京示例科技有限公司").containsEntry("clausesChecked", 3);
        verify(reviews).responseCheck("t1", "p1", "北京示例科技有限公司", null, true, 1000);
    }

    @Test
    void runWritesOnlyP01IssuesWhenNoDocumentParsed() {
        when(documents.listBySubject("t1", "p1", "北京示例科技有限公司", 200))
                .thenReturn(List.of(doc("doc_1", "bid", "FAILED")));
        when(findings.resetFindings("t1", "p1", "A05", "北京示例科技有限公司", false)).thenReturn(0);
        when(findings.resetFindings("t1", "p1", "P01", "北京示例科技有限公司", false)).thenReturn(1);

        Map<String, Object> result = service.run("t1", "p1", "北京示例科技有限公司", null, true);

        assertThat(result).containsEntry("clausesChecked", 0)
                .containsEntry("documentIssues", 1)
                .containsEntry("removedPrevious", 1)
                .containsEntry("scored", 0);
        assertThat(String.valueOf(result.get("method"))).contains("文件可用性");
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Map<String, Object>>> cap = ArgumentCaptor.forClass(List.class);
        verify(findings).addFindings(eq("t1"), eq("p1"), cap.capture());
        assertThat(cap.getValue()).hasSize(1);
        assertThat(cap.getValue().get(0)).containsEntry("checkCode", "P01").containsEntry("severity", "HIGH");
    }

    @Test
    void runRejectsSubjectWithoutBidDocuments() {
        when(documents.listBySubject("t1", "p1", "查无此人", 200)).thenReturn(List.of());

        assertThatThrownBy(() -> service.run("t1", "p1", "查无此人", null, true))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.PARAM_INVALID));
        verify(reviews, never()).responseCheck(any(), any(), any(), any(), anyBoolean(), anyInt());
    }

    @Test
    void matrixLeftJoinsClausesWithFindingsAndSummarisesSeverity() {
        Map<String, Object> clause1 = clause("clc_1", "qualification", "营业执照");
        Map<String, Object> clause2 = clause("clc_2", "disqualify", "废标条款");
        when(clauses.listBaseline("t1", "p1", null, 1000)).thenReturn(List.of(clause1, clause2));
        List<Map<String, Object>> stored = new ArrayList<>();
        stored.add(finding("fnd_1", "clc_1", "A05", "supported", "HIGH", "closed", "北京示例科技有限公司"));
        stored.add(finding("fnd_2", "doc_bad", "P01", "suspect", "HIGH", "open", "北京示例科技有限公司"));
        when(findings.list("t1", "p1", null, null, null, null, null, "北京示例科技有限公司", null, 5000))
                .thenReturn(stored);

        Map<String, Object> matrix = service.matrix("t1", "p1", "北京示例科技有限公司", 1000);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) matrix.get("rows");
        assertThat(rows).hasSize(2);
        assertThat(rows.get(0)).containsEntry("clauseId", "clc_1").containsEntry("verdict", "supported")
                .containsEntry("severityLabel", "高风险").containsEntry("suggestion", "补齐材料");
        assertThat(rows.get(1)).containsEntry("clauseId", "clc_2").containsEntry("status", "pending")
                .containsEntry("verdictLabel", "待检查").containsEntry("needsReview", false);
        assertThat(matrix).containsEntry("clausesTotal", 2).containsEntry("checked", 1)
                .containsEntry("pending", 1).containsEntry("pendingReview", 1);
        @SuppressWarnings("unchecked")
        Map<String, Object> summary = (Map<String, Object>) matrix.get("summary");
        assertThat(summary).containsEntry("documentIssues", 1).containsEntry("clausesTotal", 2);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> bySeverity = (List<Map<String, Object>>) matrix.get("bySeverity");
        assertThat(BidPrecheckPolicy.severityCount(bySeverity, "HIGH")).isEqualTo(1);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> issues = (List<Map<String, Object>>) matrix.get("issues");
        assertThat(issues).hasSize(1);
        assertThat(issues.get(0)).containsEntry("checkCode", "P01");
    }

    @Test
    void baselineMatrixListsPendingClausesWithoutSubject() {
        Map<String, Object> clause1 = clause("clc_1", "qualification", "营业执照");
        Map<String, Object> clause2 = clause("clc_2", "disqualify", "废标条款");
        when(clauses.listBaseline("t1", "p1", null, 1000)).thenReturn(List.of(clause1, clause2));

        Map<String, Object> matrix = service.baselineMatrix("t1", "p1", 1000);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) matrix.get("rows");
        assertThat(rows).hasSize(2);
        assertThat(rows.get(0)).containsEntry("clauseId", "clc_1").containsEntry("status", "pending")
                .containsEntry("verdictLabel", "待检查");
        assertThat(matrix).containsEntry("clausesTotal", 2).containsEntry("checked", 0)
                .containsEntry("pending", 2).containsEntry("subject", "");
        assertThat(String.valueOf(matrix.get("method"))).contains("条款底账");
        verify(findings, never()).list(any(), any(), any(), any(), any(), any(), any(), any(), any(), anyInt());
    }

    @Test
    void reportCarriesMatrixRowsAndSummary() {
        when(clauses.listBaseline("t1", "p1", null, 1000)).thenReturn(List.of(clause("clc_1", "format", "签章")));
        when(findings.list("t1", "p1", null, null, null, null, null, "北京示例科技有限公司", null, 5000))
                .thenReturn(List.of());

        Map<String, Object> report = service.report("t1", "p1", " 北京示例科技有限公司 ", 1000);

        assertThat(report).containsEntry("subject", "北京示例科技有限公司")
                .containsEntry("projectId", "p1")
                .containsKeys("generatedAt", "disclaimer", "summary", "byVerdict", "rows");
        @SuppressWarnings("unchecked")
        Map<String, Object> summary = (Map<String, Object>) report.get("summary");
        assertThat(summary).containsEntry("clausesTotal", 1).containsEntry("pending", 1);
    }

    private static Map<String, Object> clause(String id, String category, String title) {
        Map<String, Object> clause = new LinkedHashMap<>();
        clause.put("clauseId", id);
        clause.put("code", "1." + id);
        clause.put("title", title);
        clause.put("body", title + "要求正文");
        clause.put("category", category);
        clause.put("theme", "license");
        clause.put("locator", "第一章");
        return clause;
    }

    private static Map<String, Object> finding(String id, String clauseId, String checkCode, String verdict,
            String severity, String status, String subject) {
        Map<String, Object> finding = new LinkedHashMap<>();
        finding.put("findingId", id);
        finding.put("clauseId", "A05".equals(checkCode) ? clauseId : null);
        finding.put("documentId", "P01".equals(checkCode) ? clauseId : "doc_1");
        finding.put("checkCode", checkCode);
        finding.put("subject", subject);
        finding.put("verdict", verdict);
        finding.put("verdictLabel", BidConstants.VERDICT_LABELS.get(verdict));
        finding.put("severity", severity);
        finding.put("severityLabel", BidConstants.SEVERITY_LABELS.get(severity));
        finding.put("evidence", "证据");
        finding.put("suggestion", "补齐材料");
        finding.put("status", status);
        finding.put("reviewer", null);
        finding.put("reviewNote", null);
        return finding;
    }

    private static BidDocumentView doc(String id, String kind, String parseStatus) {
        return new BidDocumentView(id, "t1", "p1", id + ".docx", kind, "北京示例科技有限公司",
                "V1", "application/pdf", 512, "hash", "t1/p1/" + id, "READY", parseStatus, 0, null,
                LocalDateTime.now());
    }
}
