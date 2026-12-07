package com.inloe.poc.bid.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.inloe.poc.bid.BidExportService;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class BidExportToolsTest {

    private final BidExportService exports = mock(BidExportService.class);

    @Test
    void exportToolsRequireAdminAndClampLimit() {
        when(exports.exportPlan("t1", "p1", null, false, 3000, "task_1"))
                .thenReturn(Map.of("artifactId", "art_1"));
        when(exports.exportReport("t1", "p1", "doc_1", true, 3000, "task_1"))
                .thenReturn(Map.of("artifactId", "art_2"));

        BidExportPlanTool plan = new BidExportPlanTool(exports);
        BidExportReportTool report = new BidExportReportTool(exports);
        assertThat(plan.spec().level()).isEqualTo(BidToolLevel.T4);
        assertThat(report.spec().level()).isEqualTo(BidToolLevel.T4);
        assertThat(plan.spec().param("documentId").required()).isFalse();
        assertThat(plan.spec().param("includeDisabled").type()).isEqualTo("boolean");

        plan.execute(ctx(), Map.of("limit", 9999));
        report.execute(ctx(), Map.of("documentId", "doc_1", "includeDisabled", true, "limit", 9999));
        verify(exports).exportPlan("t1", "p1", null, false, 3000, "task_1");
        verify(exports).exportReport("t1", "p1", "doc_1", true, 3000, "task_1");
    }

    @Test
    void artifactListIsReadOnlyAndFiltersKind() {
        when(exports.listArtifacts("t1", "p1", "plan", 200)).thenReturn(Map.of("artifacts", List.of()));
        BidArtifactListTool tool = new BidArtifactListTool(exports);

        assertThat(tool.spec().level()).isEqualTo(BidToolLevel.T1);
        assertThat(tool.spec().param("kind").enumValues()).contains("plan", "report", "other");

        tool.execute(ctx(), Map.of("kind", "plan", "limit", 999));
        verify(exports).listArtifacts("t1", "p1", "plan", 200);
    }

    private static BidToolContext ctx() {
        return new BidToolContext("t1", "p1", "task_1", "admin");
    }
}
