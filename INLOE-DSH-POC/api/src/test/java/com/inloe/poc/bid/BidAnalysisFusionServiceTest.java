package com.inloe.poc.bid;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.inloe.poc.bid.BidDocumentTaskRepository.CompletedAnalysis;
import com.inloe.poc.bid.writing.BidWritingStore;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class BidAnalysisFusionServiceTest {

    private final BidDocumentTaskRepository documentTasks = mock(BidDocumentTaskRepository.class);
    private final BidClauseStore clauses = mock(BidClauseStore.class);
    private final BidWritingStore writing = mock(BidWritingStore.class);
    private final BidAnalysisFusionService service = new BidAnalysisFusionService(documentTasks, clauses, writing);

    @Test
    void fuseClausesConvertsAnalysisIntoCategorizedThemedClauses() {
        when(documentTasks.latestCompletedAnalysis("t1", "p1"))
                .thenReturn(List.of(new CompletedAnalysis("doc_1", "task_1", analysis())));
        when(clauses.replaceAiClauses(eq("t1"), eq("p1"), eq("doc_1"), anyList())).thenReturn(6);

        int written = service.fuseClauses("t1", "p1");

        assertThat(written).isEqualTo(6);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<BidClauseStore.AiClause>> captor = ArgumentCaptor.forClass(List.class);
        verify(clauses).replaceAiClauses(eq("t1"), eq("p1"), eq("doc_1"), captor.capture());
        List<BidClauseStore.AiClause> rows = captor.getValue();
        assertThat(rows).extracting(BidClauseStore.AiClause::code)
                .containsExactly("AI-Q1", "AI-Q2", "AI-S1", "AI-K1", "AI-R1", "AI-C1");
        BidClauseStore.AiClause qual = rows.get(0);
        assertThat(qual.category()).isEqualTo("qualification");
        assertThat(qual.theme()).isEqualTo("license");
        assertThat(qual.body()).isEqualTo("投标人须具有有效的营业执照");
        assertThat(qual.locator()).contains("AI 分析", "第3页", "节1.2");
        assertThat(qual.sourceHash()).hasSize(64);
        assertThat(qual.ruleRef()).contains("tender-analysis", "task_1");
        assertThat(rows.get(1).category()).isEqualTo("disqualify");
        assertThat(rows.get(1).theme()).isEqualTo("bond");
        assertThat(rows.get(2).category()).isEqualTo("scoring");
        assertThat(rows.get(2).theme()).isEqualTo("license");
        assertThat(rows.get(2).body()).contains("每提供一个证书得1分");
        assertThat(rows.get(3).category()).isEqualTo("mandatory");
        assertThat(rows.get(3).theme()).isEqualTo("unclassified");
        assertThat(rows.get(4).category()).isEqualTo("disqualify");
        assertThat(rows.get(5).category()).isEqualTo("manual_review");
    }

    @Test
    void fuseClausesDeduplicatesSameExtractedTextAcrossSections() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("qualifications", List.of(Map.of(
                "id", "Q1",
                "requirement", "投标人须具有有效的营业执照",
                "evidence", Map.of("page", "3"))));
        result.put("risks", List.of(Map.of(
                "type", "合规",
                "description", "投标人须具有有效的营业执照",
                "consequence", "")));
        when(documentTasks.latestCompletedAnalysis("t1", "p1"))
                .thenReturn(List.of(new CompletedAnalysis("doc_1", "task_1", result)));
        when(clauses.replaceAiClauses(eq("t1"), eq("p1"), eq("doc_1"), anyList())).thenReturn(1);

        service.fuseClauses("t1", "p1");

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<BidClauseStore.AiClause>> captor = ArgumentCaptor.forClass(List.class);
        verify(clauses).replaceAiClauses(eq("t1"), eq("p1"), eq("doc_1"), captor.capture());
        assertThat(captor.getValue()).hasSize(1);
        assertThat(captor.getValue().get(0).category()).isEqualTo("qualification");
    }

    @Test
    void extractWritingFactsAddsPendingReferenceFactsFromAnalysis() {
        when(documentTasks.latestCompletedAnalysis("t1", "p1"))
                .thenReturn(List.of(new CompletedAnalysis("doc_1", "task_1", analysis())));

        int count = service.extractWritingFacts("t1", "p1", "draft_1");

        assertThat(count).isGreaterThanOrEqualTo(7);
        verify(writing).insertFactIfAbsent("t1", "p1", "draft_1", "ai_project_name",
                "AI分析·项目名称", "金隅示例项目", "AI 分析提取·待确认（task_1）");
        verify(writing).insertFactIfAbsent("t1", "p1", "draft_1", "ai_bid_deadline",
                "AI分析·投标截止时间", "2026-12-31", "AI 分析提取·待确认（task_1）");
        verify(writing).insertFactIfAbsent(eq("t1"), eq("p1"), eq("draft_1"), eq("ai_qualification_1"),
                eq("AI分析·资格要求1·投标人须具有有效的营业执照"), eq("投标人须具有有效的营业执照"),
                eq("AI 分析提取·待确认（task_1）"));
        verify(writing).insertFactIfAbsent(eq("t1"), eq("p1"), eq("draft_1"), eq("ai_key_term_1"),
                eq("AI分析·关键条款1·交货周期"), eq("自合同签订之日起20个自然日内"),
                eq("AI 分析提取·待确认（task_1）"));
        verify(writing).insertFactIfAbsent(eq("t1"), eq("p1"), eq("draft_1"), eq("ai_scoring_1"),
                eq("AI分析·评分项1·投标人实力"), eq("每提供一个证书得1分，最多得4分"),
                eq("AI 分析提取·待确认（task_1）"));
    }

    @Test
    void extractWritingFactsReturnsZeroWhenNoCompletedAnalysis() {
        when(documentTasks.latestCompletedAnalysis("t1", "p1")).thenReturn(List.of());

        assertThat(service.extractWritingFacts("t1", "p1", "draft_1")).isZero();
    }

    @Test
    void fuseClausesUnwrapsAnalysisEnvelope() {
        Map<String, Object> wrapped = new LinkedHashMap<>();
        wrapped.put("data", analysis());
        when(documentTasks.latestCompletedAnalysis("t1", "p1"))
                .thenReturn(List.of(new CompletedAnalysis("doc_1", "task_1", wrapped)));
        when(clauses.replaceAiClauses(eq("t1"), eq("p1"), eq("doc_1"), anyList())).thenReturn(6);

        assertThat(service.fuseClauses("t1", "p1")).isEqualTo(6);
    }

    private static Map<String, Object> analysis() {
        Map<String, Object> overview = new LinkedHashMap<>();
        overview.put("projectName", "金隅示例项目");
        overview.put("bidDeadline", "2026-12-31");
        overview.put("budget", "");

        Map<String, Object> qualifications = new LinkedHashMap<>();
        qualifications.put("id", "Q1");
        qualifications.put("category", "资格");
        qualifications.put("requirement", "投标人须具有有效的营业执照");
        qualifications.put("mandatory", true);
        qualifications.put("disqualifying", false);
        qualifications.put("confidence", 0.8);
        qualifications.put("evidence", evidence("3", "1.2", "投标人须具有有效的营业执照"));
        Map<String, Object> disqualify = new LinkedHashMap<>();
        disqualify.put("id", "Q2");
        disqualify.put("requirement", "未按要求提交投标保证金的，将被否决投标");
        disqualify.put("disqualifying", true);
        disqualify.put("evidence", evidence("8", "", "未按要求提交投标保证金的，将被否决投标"));

        Map<String, Object> scoring = new LinkedHashMap<>();
        scoring.put("method", "综合评分法");
        scoring.put("items", List.of(Map.of(
                "item", "投标人实力",
                "criteria", "每提供一个证书得1分，最多得4分",
                "maxScore", 4,
                "confidence", 0.7,
                "evidence", evidence("12", "3.1", "每提供一个证书得1分，最多得4分"))));

        Map<String, Object> keyTerms = new LinkedHashMap<>();
        keyTerms.put("term", "交货周期");
        keyTerms.put("value", "自合同签订之日起20个自然日内");
        keyTerms.put("evidence", evidence("6", "1.3.2", "交货周期"));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("overview", overview);
        result.put("qualifications", List.of(qualifications, disqualify));
        result.put("scoring", scoring);
        result.put("keyTerms", List.of(keyTerms));
        result.put("risks", List.of(Map.of(
                "type", "废标",
                "description", "逾期未交纳投标保证金作废标处理",
                "consequence", "可能被认定为废标或无效投标",
                "confidence", 0.6,
                "evidence", evidence("9", "1.1", "逾期未交纳投标保证金作废标处理"))));
        result.put("clarifications", List.of(Map.of(
                "question", "日期如何填写",
                "reason", "原文含占位信息",
                "evidence", evidence("20", "", "日期：_____"))));
        return result;
    }

    private static Map<String, Object> evidence(String page, String section, String quote) {
        Map<String, Object> ev = new LinkedHashMap<>();
        ev.put("page", page);
        ev.put("section", section);
        ev.put("quote", quote);
        ev.put("verified", true);
        return ev;
    }
}
