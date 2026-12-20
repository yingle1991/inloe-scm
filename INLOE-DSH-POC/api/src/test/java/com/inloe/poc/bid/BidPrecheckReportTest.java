package com.inloe.poc.bid;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class BidPrecheckReportTest {

    @Test
    void rendersEscapedHtmlReportWithSeveritySuggestionsAndDocIssues() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("code", "A05-1");
        row.put("title", "<script>alert(1)</script>");
        row.put("body", "正文 & 要求");
        row.put("locator", "第一章");
        row.put("categoryLabel", "废标红线");
        row.put("themeLabel", "评审与否决");
        row.put("verdict", "violated");
        row.put("verdictLabel", "已验证不满足");
        row.put("severity", "BLOCKER");
        row.put("severityLabel", "废标阻断");
        row.put("evidence", "证据 <b>x</b>");
        row.put("limitation", "限制");
        row.put("suggestion", "立即核对否决条款原文");
        row.put("statusLabel", "待复核");
        Map<String, Object> docIssue = new LinkedHashMap<>();
        docIssue.put("documentId", "doc_bad");
        docIssue.put("verdict", "suspect");
        docIssue.put("verdictLabel", "疑似问题");
        docIssue.put("severity", "HIGH");
        docIssue.put("severityLabel", "高风险");
        docIssue.put("evidence", "解析失败");
        docIssue.put("suggestion", "重新上传并解析");
        docIssue.put("status", "open");

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("clausesTotal", 1);
        summary.put("checked", 1);
        summary.put("pending", 0);
        summary.put("pendingReview", 1);
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("subject", "北京<示例>科技有限公司");
        report.put("projectId", "p1");
        report.put("generatedAt", "2026-12-19T10:00:00Z");
        report.put("method", "A05 + P01");
        report.put("disclaimer", "仅供参考");
        report.put("summary", summary);
        report.put("byVerdict", List.of(Map.of("label", "已验证不满足", "count", 1)));
        report.put("bySeverity", List.of(Map.of("severity", "BLOCKER", "label", "废标阻断", "count", 1)));
        report.put("rows", List.of(row));
        report.put("docIssues", List.of(docIssue));

        String html = BidPrecheckReport.html(report);

        assertThat(html).contains("投标文件事前审核报告")
                .contains("北京&lt;示例&gt;科技有限公司")
                .contains("&lt;script&gt;alert(1)&lt;/script&gt;")
                .contains("证据 &lt;b&gt;x&lt;/b&gt;")
                .contains("立即核对否决条款原文")
                .contains("文件可用性问题（P01）")
                .contains("重新上传并解析")
                .contains("投标响应矩阵")
                .doesNotContain("<script>");
    }
}
