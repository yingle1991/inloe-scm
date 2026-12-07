package com.inloe.poc.bid.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.inloe.poc.bid.BidClauseService;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class BidClauseToolsTest {

    private final BidClauseService service = mock(BidClauseService.class);

    @Test
    void extractDefaultsAssistToAutoAndRequiresDocument() {
        when(service.extract("t1", "p1", "doc_1", "auto")).thenReturn(Map.of("clausesWritten", 3));
        BidClauseExtractTool tool = new BidClauseExtractTool(service);

        Map<String, Object> result = tool.execute(
                new BidToolContext("t1", "p1", "task_1", "analyst"), Map.of("documentId", "doc_1"));

        assertThat(result).containsEntry("clausesWritten", 3);
        verify(service).extract("t1", "p1", "doc_1", "auto");

        assertThatThrownBy(() -> tool.execute(
                new BidToolContext("t1", "p1", "task_1", "analyst"), Map.of()))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.PARAM_INVALID));
    }

    @Test
    void extractPassesExplicitAssist() {
        when(service.extract("t1", "p1", "doc_1", "off")).thenReturn(Map.of());
        new BidClauseExtractTool(service).execute(
                new BidToolContext("t1", "p1", "task_1", "analyst"),
                Map.of("documentId", "doc_1", "assist", "off"));
        verify(service).extract("t1", "p1", "doc_1", "off");
    }

    @Test
    void listClampsLimitAndDefaultsEnabledOnly() {
        when(service.list("t1", "p1", "disqualify", null, null, false, 500, 0)).thenReturn(Map.of());
        BidClauseListTool tool = new BidClauseListTool(service);

        tool.execute(new BidToolContext("t1", "p1", "task_1", "viewer"),
                Map.of("category", "disqualify", "limit", 5000));

        verify(service).list("t1", "p1", "disqualify", null, null, false, 500, 0);
    }

    @Test
    void updateRequiresClauseIdAndPassesBoolean() {
        when(service.update("t1", "clause_1", null, "bond", true, null)).thenReturn(Map.of());
        BidClauseUpdateTool tool = new BidClauseUpdateTool(service);

        tool.execute(new BidToolContext("t1", "p1", "task_1", "analyst"),
                Map.of("clauseId", "clause_1", "theme", "bond", "enabled", true));

        verify(service).update("t1", "clause_1", null, "bond", true, null);

        assertThatThrownBy(() -> tool.execute(
                new BidToolContext("t1", "p1", "task_1", "analyst"), Map.of()))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.PARAM_INVALID));
    }

    @Test
    void indexBuildIncludesDisabledByDefaultAndClampsLimit() {
        when(service.indexBuild("t1", "p1", null, true, 3000)).thenReturn(Map.of());
        BidIndexBuildTool tool = new BidIndexBuildTool(service);

        tool.execute(new BidToolContext("t1", "p1", "task_1", "analyst"), Map.of("limit", 9999));

        verify(service).indexBuild("t1", "p1", null, true, 3000);
    }

    @Test
    void indexBuildHonorsExplicitDisabledExclusion() {
        when(service.indexBuild("t1", "p1", "doc_1", false, 500)).thenReturn(Map.of());
        new BidIndexBuildTool(service).execute(
                new BidToolContext("t1", "p1", "task_1", "analyst"),
                Map.of("includeDisabled", false, "documentId", "doc_1"));
        verify(service).indexBuild("t1", "p1", "doc_1", false, 500);
    }

    @Test
    void indexMatrixDefaultsEnabledOnly() {
        when(service.indexMatrix("t1", "p1", true)).thenReturn(Map.of("grandTotal", 0));
        BidIndexMatrixTool tool = new BidIndexMatrixTool(service);

        tool.execute(new BidToolContext("t1", "p1", "task_1", "viewer"), Map.of());

        verify(service).indexMatrix("t1", "p1", true);
    }

    @Test
    void specsCarryExpectedLevelsAndParams() {
        assertThat(new BidClauseExtractTool(service).spec().level()).isEqualTo(BidToolLevel.T3);
        assertThat(new BidClauseListTool(service).spec().level()).isEqualTo(BidToolLevel.T1);
        assertThat(new BidClauseUpdateTool(service).spec().level()).isEqualTo(BidToolLevel.T2);
        assertThat(new BidIndexBuildTool(service).spec().level()).isEqualTo(BidToolLevel.T2);
        assertThat(new BidIndexMatrixTool(service).spec().level()).isEqualTo(BidToolLevel.T1);

        BidToolSpec extract = new BidClauseExtractTool(service).spec();
        assertThat(extract.param("assist").enumValues()).containsExactly("off", "auto");
        assertThat(extract.param("documentId").required()).isTrue();
        BidToolSpec list = new BidClauseListTool(service).spec();
        assertThat(list.param("category").enumValues()).contains("disqualify", "manual_review");
        BidToolSpec index = new BidIndexBuildTool(service).spec();
        assertThat(index.params()).extracting(BidToolParam::name)
                .containsExactly("documentId", "includeDisabled", "limit");
    }
}
