package com.inloe.poc.bid;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.inloe.poc.bid.clause.BidClauseBlock;
import com.inloe.poc.bid.clause.BidClauseDraft;
import com.inloe.poc.bid.clause.BidModelAssist;
import com.inloe.poc.bid.tools.BidToolException;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class BidClauseServiceTest {

    private final BidDocumentRepository documents = mock(BidDocumentRepository.class);
    private final BidBlockStore blocks = mock(BidBlockStore.class);
    private final BidClauseStore clauses = mock(BidClauseStore.class);
    private final BidClauseService service = new BidClauseService(documents, blocks, clauses);

    @Test
    void extractRejectsMissingDocument() {
        when(documents.find("t1", "p1", "doc_x")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.extract("t1", "p1", "doc_x", "auto"))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.DOCUMENT_NOT_FOUND));
        verify(blocks, never()).listForCategorize(anyString(), anyString(), anyString(), anyInt());
    }

    @Test
    void extractRejectsDocumentWithoutBlocks() {
        when(documents.find("t1", "p1", "doc_1")).thenReturn(Optional.of(document()));
        when(blocks.listForCategorize("t1", "p1", "doc_1", 5000)).thenReturn(List.of());

        assertThatThrownBy(() -> service.extract("t1", "p1", "doc_1", "auto"))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.PARSE_EMPTY));
    }

    @Test
    void extractWritesClausesAndReportsStats() {
        when(documents.find("t1", "p1", "doc_1")).thenReturn(Optional.of(document()));
        when(blocks.listForCategorize("t1", "p1", "doc_1", 5000)).thenReturn(List.of(
                block(0, "5.2 投标人应当提供营业执照复印件", ""),
                block(1, "投标文件包含目录", "")));
        when(clauses.countMethod("t1", "p1", "doc_1", "manual")).thenReturn(2);
        when(clauses.replaceClauses(eq("t1"), eq("p1"), eq("doc_1"), anyList())).thenReturn(2);
        when(clauses.categorySummary("t1", "p1")).thenReturn(List.of(summary("qualification", 1)));

        Map<String, Object> result = service.extract("t1", "p1", "doc_1", "auto");

        assertThat(result).containsEntry("blocksRead", 2)
                .containsEntry("clausesWritten", 2)
                .containsEntry("clausesByRule", 2)
                .containsEntry("clausesEnabled", 1)
                .containsEntry("clausesLowSignal", 1)
                .containsEntry("manualOverwritten", 2)
                .containsEntry("coverage", 100.0);
        assertThat(result.get("summary")).asList().hasSize(1);
        assertThat(result.get("sample")).asList().hasSize(2);
        @SuppressWarnings("unchecked")
        Map<String, Object> assist = (Map<String, Object>) result.get("assist");
        assertThat(assist).containsEntry("mode", "auto").containsEntry("candidates", 0);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<com.inloe.poc.bid.clause.BidClauseDraft>> captor =
                ArgumentCaptor.forClass(List.class);
        verify(clauses).replaceClauses(eq("t1"), eq("p1"), eq("doc_1"), captor.capture());
        assertThat(captor.getValue()).extracting(com.inloe.poc.bid.clause.BidClauseDraft::category)
                .containsExactly("qualification", "drafting");
    }

    @Test
    void extractWithAssistOffSkipsCandidateScan() {
        when(documents.find("t1", "p1", "doc_1")).thenReturn(Optional.of(document()));
        when(blocks.listForCategorize("t1", "p1", "doc_1", 5000)).thenReturn(List.of(
                block(0, "投标人需在开标前完成现场踏勘并签到", "第二章 投标人须知")));
        when(clauses.replaceClauses(anyString(), anyString(), anyString(), anyList())).thenReturn(1);
        when(clauses.categorySummary("t1", "p1")).thenReturn(List.of());

        Map<String, Object> result = service.extract("t1", "p1", "doc_1", "off");

        @SuppressWarnings("unchecked")
        Map<String, Object> assist = (Map<String, Object>) result.get("assist");
        assertThat(assist).containsEntry("mode", "off").containsEntry("candidates", 0);
    }

    @Test
    void extractWithAssistAutoCountsCandidatesButSkipsModel() {
        when(documents.find("t1", "p1", "doc_1")).thenReturn(Optional.of(document()));
        when(blocks.listForCategorize("t1", "p1", "doc_1", 5000)).thenReturn(List.of(
                block(0, "投标人需在开标前完成现场踏勘并签到", "第二章 投标人须知")));
        when(clauses.replaceClauses(anyString(), anyString(), anyString(), anyList())).thenReturn(0);
        when(clauses.categorySummary("t1", "p1")).thenReturn(List.of());

        Map<String, Object> result = service.extract("t1", "p1", "doc_1", "auto");

        @SuppressWarnings("unchecked")
        Map<String, Object> assist = (Map<String, Object>) result.get("assist");
        assertThat(assist).containsEntry("mode", "auto").containsEntry("candidates", 1);
        assertThat(assist.get("skipped")).asString().contains("未接入模型消歧");
    }

    @Test
    void extractMergesModelAssistClausesAndStats() {
        when(documents.find("t1", "p1", "doc_1")).thenReturn(Optional.of(document()));
        when(blocks.listForCategorize("t1", "p1", "doc_1", 5000)).thenReturn(List.of(
                block(0, "投标人需在开标前完成现场踏勘并签到", "第二章 投标人须知")));
        BidModelAssist model = mock(BidModelAssist.class);
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("mode", "auto");
        stats.put("candidates", 1);
        stats.put("accepted", 1);
        when(model.assist(eq("t1"), anyList(), eq("auto"))).thenReturn(new BidModelAssist.Outcome(
                List.of(new BidClauseDraft("qualification", null, "现场踏勘", "投标人需在开标前完成现场踏勘并签到",
                        "第二章 投标人须知", "", 1, "locator", "hash", List.of("现场踏勘"), true, 0,
                        "llm_assist", "模型消歧（置信 0.82，待人工复核）")),
                stats));
        when(clauses.replaceClauses(eq("t1"), eq("p1"), eq("doc_1"), anyList())).thenReturn(1);
        when(clauses.categorySummary("t1", "p1")).thenReturn(List.of());
        BidClauseService withAssist = new BidClauseService(documents, blocks, clauses, model);

        Map<String, Object> result = withAssist.extract("t1", "p1", "doc_1", "auto");

        assertThat(result).containsEntry("clausesByRule", 0)
                .containsEntry("clausesByLlm", 1)
                .containsEntry("clausesWritten", 1);
        assertThat(result.get("assist")).isEqualTo(stats);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<BidClauseDraft>> captor = ArgumentCaptor.forClass(List.class);
        verify(clauses).replaceClauses(eq("t1"), eq("p1"), eq("doc_1"), captor.capture());
        assertThat(captor.getValue()).singleElement()
                .extracting(BidClauseDraft::method).isEqualTo("llm_assist");
    }

    @Test
    void listTruncatesBodyAndAddsLabels() {
        String body = "条".repeat(650);
        when(clauses.list("t1", "p1", "disqualify", null, null, true, 50, 0))
                .thenReturn(List.of(row("clause_1", "disqualify", null, body)));
        when(clauses.categorySummary("t1", "p1")).thenReturn(List.of(summary("disqualify", 1)));

        Map<String, Object> result = service.list("t1", "p1", "disqualify", null, null, false, 50, 0);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) result.get("clauses");
        assertThat(items).hasSize(1);
        Map<String, Object> item = items.get(0);
        assertThat((String) item.get("body")).endsWith("…");
        assertThat(item).containsEntry("bodyTruncated", true)
                .containsEntry("categoryLabel", "废标红线")
                .containsEntry("themeLabel", "未归类");
    }

    @Test
    void listRejectsUnknownCategoryOrTheme() {
        assertThatThrownBy(() -> service.list("t1", "p1", "unknown", null, null, false, 50, 0))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.PARAM_INVALID));
        assertThatThrownBy(() -> service.list("t1", "p1", null, "unknown", null, false, 50, 0))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.PARAM_INVALID));
        verify(clauses, never()).list(anyString(), anyString(), any(), any(), any(), anyBoolean(),
                anyInt(), anyInt());
    }

    @Test
    void updateRequiresAtLeastOneField() {
        assertThatThrownBy(() -> service.update("t1", "clause_1", null, null, null, null))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.PARAM_INVALID));
    }

    @Test
    void updateMarksManualAndReportsFields() {
        when(clauses.update("t1", "clause_1", "mandatory", null, false)).thenReturn(true);

        Map<String, Object> result = service.update("t1", "clause_1", "mandatory", null, false, "改判");

        assertThat(result).containsEntry("clauseId", "clause_1")
                .containsEntry("noteRecorded", true);
        assertThat(result.get("updated")).asList().containsExactly("category", "enabled");
    }

    @Test
    void updateMissingClauseReturnsNotFound() {
        when(clauses.update("t1", "clause_x", null, null, true)).thenReturn(false);

        assertThatThrownBy(() -> service.update("t1", "clause_x", null, null, true, null))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.CLAUSE_NOT_FOUND));
    }

    @Test
    void indexBuildKeepsManualThemesAndIndexesTheRest() {
        when(clauses.list("t1", "p1", null, null, null, false, 500, 0)).thenReturn(List.of(
                indexedRow("clause_1", "manual", "personnel", "拟派项目经理"),
                indexedRow("clause_2", "manual", null, "营业执照副本"),
                indexedRow("clause_3", "rule", null, "项目工期为90天")));
        when(clauses.setIndex(eq("t1"), anyList())).thenReturn(2);
        when(clauses.themeSummary("t1", "p1", false)).thenReturn(matrix());

        Map<String, Object> result = service.indexBuild("t1", "p1", null, true, 500);

        assertThat(result).containsEntry("clausesRead", 3)
                .containsEntry("clausesIndexed", 2)
                .containsEntry("manualKept", 1);
        assertThat(result.get("sample")).asList().hasSize(2);
        assertThat(result.get("matrix")).isEqualTo(matrix());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<BidClauseStore.IndexRow>> captor = ArgumentCaptor.forClass(List.class);
        verify(clauses).setIndex(eq("t1"), captor.capture());
        assertThat(captor.getValue()).extracting(BidClauseStore.IndexRow::theme)
                .containsExactly("license", "delivery");
    }

    @Test
    void indexBuildHonorsEnabledOnlyAndMatrixFlag() {
        when(documents.find("t1", "p1", "doc_1")).thenReturn(Optional.of(document()));
        when(clauses.list("t1", "p1", null, null, "doc_1", true, 500, 0)).thenReturn(List.of());
        when(clauses.setIndex(eq("t1"), anyList())).thenReturn(0);
        when(clauses.themeSummary("t1", "p1", true)).thenReturn(matrix());

        service.indexBuild("t1", "p1", "doc_1", false, 500);

        verify(clauses).list("t1", "p1", null, null, "doc_1", true, 500, 0);
        verify(clauses).themeSummary("t1", "p1", true);
    }

    @Test
    void indexMatrixReturnsThemeSummaryWithClauseSummary() {
        when(clauses.themeSummary("t1", "p1", true)).thenReturn(matrix());
        when(clauses.categorySummary("t1", "p1")).thenReturn(List.of(summary("qualification", 2)));

        Map<String, Object> result = service.indexMatrix("t1", "p1", true);

        assertThat(result).containsEntry("grandTotal", 2)
                .containsEntry("projectId", "p1");
        assertThat(result.get("clauseSummary")).asList().hasSize(1);
    }

    private static BidDocumentView document() {
        return new BidDocumentView("doc_1", "t1", "p1", "招标文件.docx", "tender", null, "V1.0",
                "application/pdf", 512, "hash", "t1/p1/a.docx", "READY", "PARSED",
                1, null, LocalDateTime.now());
    }

    private static BidClauseBlock block(int seq, String text, String chapter) {
        return new BidClauseBlock(seq, "para", text, chapter, "", 1, "locator", "hash", List.of());
    }

    private static Map<String, Object> row(String clauseId, String category, String theme, String body) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("clauseId", clauseId);
        row.put("documentId", "doc_1");
        row.put("category", category);
        row.put("theme", theme);
        row.put("title", "标题");
        row.put("body", body);
        row.put("enabled", true);
        row.put("method", "rule");
        return row;
    }

    private static Map<String, Object> indexedRow(String clauseId, String method, String theme,
            String title) {
        Map<String, Object> row = row(clauseId, "qualification", theme, title);
        row.put("method", method);
        row.put("title", title);
        return row;
    }

    private static Map<String, Object> summary(String category, int count) {
        return Map.of("category", category, "label", BidConstants.CATEGORY_LABELS.get(category),
                "count", count);
    }

    private static Map<String, Object> matrix() {
        return Map.of(
                "themes", List.of(Map.of("theme", "license", "total", 1)),
                "categories", List.of(Map.of("category", "qualification", "total", 2)),
                "grandTotal", 2);
    }
}
