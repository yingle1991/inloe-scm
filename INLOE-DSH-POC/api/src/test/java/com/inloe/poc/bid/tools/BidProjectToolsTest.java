package com.inloe.poc.bid.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.inloe.poc.bid.BidArtifactStore;
import com.inloe.poc.bid.BidClauseService;
import com.inloe.poc.bid.BidDocumentRepository;
import com.inloe.poc.bid.BidProject;
import com.inloe.poc.bid.BidProjectRepository;
import com.inloe.poc.bid.BidProjectSummary;
import com.inloe.poc.bid.BidReviewService;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class BidProjectToolsTest {

    private final BidProjectRepository projects = mock(BidProjectRepository.class);
    private final BidDocumentRepository documents = mock(BidDocumentRepository.class);
    private final BidClauseService clauses = mock(BidClauseService.class);
    private final BidReviewService reviews = mock(BidReviewService.class);
    private final BidArtifactStore artifacts = mock(BidArtifactStore.class);

    private final BidProjectCreateTool createTool = new BidProjectCreateTool(projects);
    private final BidProjectListTool listTool = new BidProjectListTool(projects);
    private final BidProjectDetailTool detailTool = new BidProjectDetailTool(projects, documents, clauses,
            reviews, artifacts);

    private static BidProject project(String id) {
        return new BidProject(id, "tenant_001", "滨江污水厂提标改造", "BBMG-2026-0017", "金隅集团",
                "BIDDER", null, "tender", "试点项目", LocalDateTime.of(2026, 12, 7, 10, 0));
    }

    @Test
    void createAppliesDefaultsAndReturnsProject() {
        when(projects.create(eq("tenant_001"), isNull(), eq("滨江污水厂提标改造"), isNull(), isNull(),
                eq("tender"), eq("试点项目")))
                .thenReturn(project("prj_001"));

        Map<String, Object> result = createTool.execute(
                new BidToolContext("tenant_001", null, "task_001", "analyst"),
                Map.of("name", " 滨江污水厂提标改造 ", "note", "试点项目"));

        assertThat(result).containsEntry("projectId", "prj_001").containsEntry("tenantId", "tenant_001");
        @SuppressWarnings("unchecked")
        Map<String, Object> view = (Map<String, Object>) result.get("project");
        assertThat(view).containsEntry("name", "滨江污水厂提标改造")
                .containsEntry("stage", "tender").containsEntry("stageLabel", "发标");
    }

    @Test
    void createKeepsExplicitFields() {
        when(projects.create(eq("tenant_001"), isNull(), eq("项目A"), eq("CODE-1"), eq("采购人"),
                eq("evaluating"), isNull()))
                .thenReturn(project("prj_002"));

        createTool.execute(new BidToolContext("tenant_001", null, null, "admin"),
                Map.of("name", "项目A", "code", "CODE-1", "buyer", "采购人", "stage", "evaluating"));

        verify(projects).create("tenant_001", null, "项目A", "CODE-1", "采购人", "evaluating", null);
    }

    @Test
    void createRejectsOverlongName() {
        assertThatThrownBy(() -> createTool.execute(
                new BidToolContext("tenant_001", null, null, "analyst"), Map.of("name", "x".repeat(256))))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.PARAM_INVALID));
        verify(projects, never()).create(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void createSpecIsT2() {
        assertThat(createTool.spec().name()).isEqualTo("inloe_bid_project_create");
        assertThat(createTool.spec().level()).isEqualTo(BidToolLevel.T2);
        assertThat(createTool.spec().param("name").required()).isTrue();
        assertThat(createTool.spec().param("stage").enumValues()).containsExactly(
                "tender", "evaluating", "awarded", "archived");
    }

    @Test
    void listReturnsCountsAndClampsLimit() {
        when(projects.listSummaries("tenant_001", 200)).thenReturn(List.of(
                new BidProjectSummary(project("prj_001"), 3, 12, 5)));

        Map<String, Object> result = listTool.execute(
                new BidToolContext("tenant_001", null, null, "viewer"), Map.of("limit", 999));

        assertThat(result).containsEntry("count", 1);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) result.get("projects");
        assertThat(rows.get(0)).containsEntry("projectId", "prj_001")
                .containsEntry("documentCount", 3L).containsEntry("clauseCount", 12L)
                .containsEntry("findingCount", 5L);
    }

    @Test
    void listSpecIsT1() {
        assertThat(listTool.spec().name()).isEqualTo("inloe_bid_project_list");
        assertThat(listTool.spec().level()).isEqualTo(BidToolLevel.T1);
    }

    @Test
    void detailFallsBackToTokenProject() {
        when(projects.find("tenant_001", "project_001")).thenReturn(Optional.of(project("project_001")));
        when(documents.list("tenant_001", "project_001", null, null, 100)).thenReturn(List.of());
        when(clauses.indexMatrix("tenant_001", "project_001", false))
                .thenReturn(Map.of("categories", List.of(), "clauseSummary", List.of(), "grandTotal", 0));
        when(reviews.listFindings(eq("tenant_001"), eq("project_001"), isNull(), isNull(), isNull(),
                isNull(), isNull(), isNull(), isNull(), anyInt()))
                .thenReturn(Map.of("findings", List.of(), "summary", Map.of("total", 0)));
        when(documents.listBidders("tenant_001", "project_001")).thenReturn(List.of());
        when(artifacts.list("tenant_001", "project_001", null, 20)).thenReturn(List.of());

        Map<String, Object> result = detailTool.execute(
                new BidToolContext("tenant_001", "project_001", null, "viewer"), Map.of());

        assertThat(result).containsKey("project").containsEntry("grandTotal", 0);
        @SuppressWarnings("unchecked")
        Map<String, Object> view = (Map<String, Object>) result.get("project");
        assertThat(view).containsEntry("projectId", "project_001");
    }

    @Test
    void detailUsesExplicitProjectIdWithinTenant() {
        when(projects.find("tenant_001", "prj_009")).thenReturn(Optional.of(project("prj_009")));
        when(documents.list(eq("tenant_001"), eq("prj_009"), isNull(), isNull(), anyInt())).thenReturn(List.of());
        when(clauses.indexMatrix("tenant_001", "prj_009", false))
                .thenReturn(Map.of("categories", List.of(), "clauseSummary", List.of(), "grandTotal", 0));
        when(reviews.listFindings(eq("tenant_001"), eq("prj_009"), any(), any(), any(), any(), any(),
                any(), any(), anyInt()))
                .thenReturn(Map.of("findings", List.of(), "summary", Map.of()));
        when(documents.listBidders("tenant_001", "prj_009")).thenReturn(List.of());
        when(artifacts.list("tenant_001", "prj_009", null, 20)).thenReturn(List.of());

        detailTool.execute(new BidToolContext("tenant_001", "project_001", null, "viewer"),
                Map.of("projectId", "prj_009"));

        verify(projects).find("tenant_001", "prj_009");
        verify(projects, never()).find(anyString(), eq("project_001"));
    }

    @Test
    void detailRejectsUnknownProject() {
        when(projects.find("tenant_001", "missing")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> detailTool.execute(
                new BidToolContext("tenant_001", "missing", null, "viewer"), Map.of()))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.PROJECT_NOT_FOUND));
    }

    @Test
    void detailRequiresProjectBindingWhenNoParam() {
        assertThatThrownBy(() -> detailTool.execute(
                new BidToolContext("tenant_001", null, null, "viewer"), Map.of()))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.PARAM_INVALID));
    }
}
