package com.inloe.poc.bid;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.inloe.poc.bid.tools.BidToolException;
import com.inloe.poc.storage.ObjectStorageService;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;

class BidExportServiceTest {

    @SuppressWarnings("unchecked")
    private final ObjectProvider<ObjectStorageService> provider = mock(ObjectProvider.class);
    private final BidClauseStore clauses = mock(BidClauseStore.class);
    private final BidDocumentRepository documents = mock(BidDocumentRepository.class);
    private final BidBlockStore blocks = mock(BidBlockStore.class);
    private final BidFindingStore findings = mock(BidFindingStore.class);
    private final BidArtifactStore artifacts = mock(BidArtifactStore.class);
    private final BidProjectRepository projects = mock(BidProjectRepository.class);
    private final ObjectStorageService storage = mock(ObjectStorageService.class);
    private final BidExportService service = new BidExportService(clauses, documents, blocks, findings,
            artifacts, projects, provider);

    @Test
    void exportPlanWritesScopedObjectAndRegistersArtifact() {
        when(provider.getIfAvailable()).thenReturn(storage);
        when(projects.findName("t1", "p1")).thenReturn(Optional.of("滨江项目"));
        when(clauses.list("t1", "p1", null, null, null, true, 1000, 0)).thenReturn(List.of(clause()));
        when(clauses.categorySummary("t1", "p1")).thenReturn(List.of(
                Map.of("category", "qualification", "label", "资格要求", "count", 1)));
        when(clauses.themeSummary("t1", "p1", true)).thenReturn(Map.of("themes", List.of(), "categories", List.of()));
        when(findings.latestByClause("t1", "p1")).thenReturn(Map.of());

        Map<String, Object> result = service.exportPlan("t1", "p1", null, false, 1000, "task_1");

        ArgumentCaptor<String> id = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        verify(storage).ensureBucket();
        verify(storage).put(eq("t1"), eq("p1"), key.capture(), any(byte[].class),
                eq("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"));
        verify(artifacts).insert(id.capture(), eq("t1"), eq("p1"), eq("plan"),
                eq("滨江项目-分派清单.xlsx"), anyString(), anyString(), any(Long.class), any(), eq("task_1"));
        assertThat(result).containsEntry("kind", "plan").containsEntry("clausesExported", 1)
                .containsEntry("artifactId", id.getValue());
        assertThat(String.valueOf(result.get("sha256"))).hasSize(64);
        assertThat(key.getValue()).isEqualTo("t1/p1/artifacts/" + id.getValue() + ".xlsx");
    }

    @Test
    void exportReportUsesDocumentStatsAndFindingSummary() {
        when(provider.getIfAvailable()).thenReturn(storage);
        when(projects.findName("t1", "p1")).thenReturn(Optional.of("滨江项目"));
        when(clauses.list("t1", "p1", null, null, "doc_1", true, 500, 0)).thenReturn(List.of(clause()));
        when(documents.list("t1", "p1", null, null, 500)).thenReturn(List.of(doc()));
        when(blocks.countByDocument("t1", "p1", "doc_1")).thenReturn(120);
        when(clauses.categorySummary("t1", "p1")).thenReturn(List.of(
                Map.of("category", "qualification", "label", "资格要求", "count", 1)));
        when(clauses.themeSummary("t1", "p1", true)).thenReturn(Map.of("themes", List.of(), "categories", List.of()));
        when(findings.summary("t1", "p1")).thenReturn(Map.of("total", 0));

        Map<String, Object> result = service.exportReport("t1", "p1", "doc_1", false, 500, "task_1");

        verify(storage).put(eq("t1"), eq("p1"), anyString(), any(byte[].class),
                eq("application/vnd.openxmlformats-officedocument.wordprocessingml.document"));
        assertThat(result).containsEntry("kind", "report").containsEntry("clausesReported", 1);
    }

    @Test
    void exportRejectsEmptyClauseSet() {
        when(provider.getIfAvailable()).thenReturn(storage);
        when(clauses.list("t1", "p1", null, null, null, true, 1000, 0)).thenReturn(List.of());

        assertThatThrownBy(() -> service.exportPlan("t1", "p1", null, false, 1000, "task_1"))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.PARAM_INVALID));
    }

    @Test
    void downloadReadsKnownArtifactAndRejectsMissing() {
        when(artifacts.find("t1", "p1", "art_x")).thenReturn(Optional.of(Map.of(
                "storageKey", "t1/p1/artifacts/a.xlsx", "name", "滨江项目-分派清单.xlsx", "kind", "plan")));
        when(provider.getIfAvailable()).thenReturn(storage);
        when(storage.readAll("t1", "p1", "t1/p1/artifacts/a.xlsx", 64L * 1024 * 1024))
                .thenReturn(new byte[] {1, 2, 3});

        BidExportService.Download download = service.download("t1", "p1", "art_x");

        assertThat(download.content()).containsExactly(1, 2, 3);
        assertThat(download.name()).isEqualTo("滨江项目-分派清单.xlsx");
        assertThat(download.contentType()).contains("spreadsheetml");
        assertThatThrownBy(() -> service.download("t1", "p1", "missing"))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.status()).isEqualTo(404));
    }

    private static BidDocumentView doc() {
        return new BidDocumentView("doc_1", "t1", "p1", "招标文件.docx", "tender", null, "V1",
                "application/pdf", 1024, "abcdef", "t1/p1/doc_1", "READY", "PARSED", 10, null, null);
    }

    private static Map<String, Object> clause() {
        Map<String, Object> clause = new LinkedHashMap<>();
        clause.put("clauseId", "clc_1");
        clause.put("documentId", "doc_1");
        clause.put("category", "qualification");
        clause.put("theme", "license");
        clause.put("code", "1.1");
        clause.put("title", "须提供营业执照");
        clause.put("body", "投标人须提供营业执照。");
        clause.put("chapter", "第一章");
        clause.put("section", "须知");
        clause.put("page", 2);
        clause.put("locator", "第2页");
        clause.put("sourceHash", "abcdef0123456789");
        clause.put("seq", 1);
        clause.put("method", "rule");
        return clause;
    }
}
