package com.inloe.poc.bid;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class BidPrecheckPolicyTest {

    @Test
    void mapsCategoryToSeverity() {
        assertThat(BidPrecheckPolicy.severityForCategory("disqualify")).isEqualTo("BLOCKER");
        assertThat(BidPrecheckPolicy.severityForCategory("qualification")).isEqualTo("HIGH");
        assertThat(BidPrecheckPolicy.severityForCategory("mandatory")).isEqualTo("HIGH");
        assertThat(BidPrecheckPolicy.severityForCategory("format")).isEqualTo("MEDIUM");
        assertThat(BidPrecheckPolicy.severityForCategory("scoring")).isEqualTo("MEDIUM");
        assertThat(BidPrecheckPolicy.severityForCategory("technical")).isEqualTo("LOW");
        assertThat(BidPrecheckPolicy.severityForCategory(null)).isEqualTo("LOW");
    }

    @Test
    void enrichesClauseFindingsWithSeverityAndSuggestion() {
        Map<String, Object> baseline = new LinkedHashMap<>();
        baseline.put("clauseId", "clc_1");
        baseline.put("category", "disqualify");
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("clauseId", "clc_1");
        item.put("checkCode", "A05");
        item.put("verdict", "violated");

        List<Map<String, Object>> out = BidPrecheckPolicy.enrichClauseFindings(List.of(item), List.of(baseline));

        assertThat(out).hasSize(1);
        assertThat(out.get(0)).containsEntry("category", "disqualify")
                .containsEntry("severity", "BLOCKER");
        assertThat(String.valueOf(out.get(0).get("suggestion"))).contains("废标红线");
    }

    @Test
    void unparsedDocumentsYieldP01FindingsOnlyForBidOrBoq() {
        List<Map<String, Object>> issues = BidPrecheckPolicy.documentAvailabilityFindings(List.of(
                doc("doc_bad", "bid", "FAILED"),
                doc("doc_ok", "bid", "PARSED"),
                doc("doc_wait", "boq", "UPLOADED")), "北京示例科技有限公司");

        assertThat(issues).hasSize(2);
        Map<String, Object> first = issues.get(0);
        assertThat(first).containsEntry("checkCode", "P01")
                .containsEntry("documentId", "doc_bad")
                .containsEntry("verdict", "suspect")
                .containsEntry("severity", "HIGH")
                .containsEntry("status", "open")
                .containsEntry("subject", "北京示例科技有限公司");
        assertThat(String.valueOf(first.get("evidence"))).contains("FAILED").contains("doc_bad.docx");
        assertThat(String.valueOf(first.get("suggestion"))).contains("重新上传并解析");
    }

    @Test
    void bySeverityCountsOnlyIssueVerdicts() {
        Map<String, Object> violated = new LinkedHashMap<>();
        violated.put("verdict", "violated");
        violated.put("severity", "BLOCKER");
        Map<String, Object> suspect = new LinkedHashMap<>();
        suspect.put("verdict", "suspect");
        suspect.put("severity", "HIGH");
        Map<String, Object> supported = new LinkedHashMap<>();
        supported.put("verdict", "supported");
        supported.put("severity", "BLOCKER");

        List<Map<String, Object>> summary = BidPrecheckPolicy.bySeverity(List.of(violated, suspect, supported));

        assertThat(BidPrecheckPolicy.severityCount(summary, "BLOCKER")).isEqualTo(1);
        assertThat(BidPrecheckPolicy.severityCount(summary, "HIGH")).isEqualTo(1);
        assertThat(BidPrecheckPolicy.severityCount(summary, "MEDIUM")).isZero();
        assertThat(BidPrecheckPolicy.severityCount(summary, "LOW")).isZero();
    }

    private static BidDocumentView doc(String id, String kind, String parseStatus) {
        return new BidDocumentView(id, "t1", "p1", id + ".docx", kind, "北京示例科技有限公司",
                "V1", "application/pdf", 512, "hash", "t1/p1/" + id, "READY", parseStatus, 0, null,
                LocalDateTime.now());
    }
}
