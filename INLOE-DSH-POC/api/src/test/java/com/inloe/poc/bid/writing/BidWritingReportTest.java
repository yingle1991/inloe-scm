package com.inloe.poc.bid.writing;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class BidWritingReportTest {

    @Test
    void rendersEscapedReportWithAllSections() {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("subject", "北京示例科技<script>alert(1)</script>有限公司");
        report.put("projectId", "project_001");
        report.put("generatedAt", "2026-12-19 10:00:00");
        report.put("method", "规则一致性检查 + 关键词覆盖");
        report.put("disclaimer", "仅供参考 <b>须核实</b>");
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("chaptersTotal", 2);
        summary.put("generated", 1);
        summary.put("wordsTotal", 1200);
        summary.put("factsPending", 1);
        summary.put("issuesTotal", 2);
        summary.put("coveragePct", 66.7);
        report.put("summary", summary);
        Map<String, Object> chapter = new LinkedHashMap<>();
        chapter.put("chapterNo", 1);
        chapter.put("title", "技术方案<svg/onload=alert(1)>");
        chapter.put("typeLabel", "扩写章");
        chapter.put("statusLabel", "已生成");
        chapter.put("versionNo", 2);
        chapter.put("wordCount", 800);
        chapter.put("needsReview", true);
        chapter.put("brief", "按招标要求扩写");
        report.put("chapters", List.of(chapter));
        Map<String, Object> issue = new LinkedHashMap<>();
        issue.put("severity", "HIGH");
        issue.put("issueType", "fact_missing");
        issue.put("issueText", "已确认事实未出现");
        issue.put("evidence", "<script>项目名称</script>");
        Map<String, Object> term = new LinkedHashMap<>();
        term.put("severity", "MEDIUM");
        term.put("issueType", "term");
        term.put("issueText", "出现禁用词");
        term.put("evidence", "我们");
        report.put("issues", List.of(issue, term));
        Map<String, Object> uncovered = new LinkedHashMap<>();
        uncovered.put("code", "1.1");
        uncovered.put("categoryLabel", "资格要求");
        uncovered.put("title", "营业执照");
        uncovered.put("body", "须提供营业执照");
        uncovered.put("locator", "第一章 <img src=x>");
        report.put("uncoveredClauses", List.of(uncovered));

        String html = BidWritingReport.html(report);

        assertTrue(html.contains("投标文件撰写自检报告"));
        assertTrue(html.contains("北京示例科技&lt;script&gt;alert(1)&lt;/script&gt;有限公司"));
        assertTrue(html.contains("技术方案&lt;svg/onload=alert(1)&gt;"));
        assertTrue(html.contains("&lt;script&gt;项目名称&lt;/script&gt;"));
        assertTrue(html.contains("第一章 &lt;img src=x&gt;"));
        assertFalse(html.contains("<script>"));
        assertFalse(html.contains("<svg"));
        assertFalse(html.contains("<img"));
        assertTrue(html.contains("章节清单"));
        assertTrue(html.contains("一致性自检问题"));
        assertTrue(html.contains("未覆盖招标要求"));
        assertTrue(html.contains("事实缺失"));
        assertTrue(html.contains("口吻/禁用词"));
        assertTrue(html.contains("66.7%"));
        assertTrue(html.contains("待人工确认"));
        assertTrue(html.contains("v2"));
    }

    @Test
    void rendersEmptyHintsAndLowSeverity() {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("subject", "示例公司");
        report.put("projectId", "project_001");
        report.put("generatedAt", "2026-12-19 10:00:00");
        report.put("method", "规则");
        report.put("disclaimer", "仅供参考");
        report.put("summary", Map.of("coveragePct", 0));
        report.put("chapters", List.of());
        Map<String, Object> issue = new LinkedHashMap<>();
        issue.put("severity", "LOW");
        issue.put("issueType", "word_count");
        issue.put("issueText", "字数不足");
        issue.put("evidence", "v1");
        report.put("issues", List.of(issue));
        report.put("uncoveredClauses", List.of());

        String html = BidWritingReport.html(report);

        assertTrue(html.contains("尚未初始化目录或生成章节"));
        assertTrue(html.contains("全部启用招标条款均在正文中命中关键词"));
        assertTrue(html.contains("字数不足"));
        assertTrue(html.contains("badge muted"));
        assertTrue(html.contains("0%"));
    }
}
