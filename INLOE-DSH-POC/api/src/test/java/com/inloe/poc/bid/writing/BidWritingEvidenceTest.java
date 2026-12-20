package com.inloe.poc.bid.writing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.inloe.poc.bid.BidClauseStore;
import com.inloe.poc.bid.BidFindingStore;
import com.inloe.poc.bid.supplier.SupplierMaterialStore;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.KnowledgeChunk;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.QueryRequest;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.QueryResponse;
import com.inloe.poc.knowledge.QianfanKnowledgeProperties;
import com.inloe.poc.knowledge.QianfanKnowledgeService;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class BidWritingEvidenceTest {

    private static SupplierMaterialStore.Qualification qual(String id, String tenant, String subject,
            String type, String name, String certNo, LocalDate from, LocalDate to, String status) {
        return new SupplierMaterialStore.Qualification(id, tenant, subject, type, name, certNo, "住建委", null,
                from, to, status, null, null, null, null, null, "u",
                "2026-01-01 00:00:00", "2026-01-01 00:00:00");
    }

    @Test
    void collectUsesConfiguredQianfanProjectInsteadOfInternalProjectId() {
        BidClauseStore clauses = mock(BidClauseStore.class);
        BidFindingStore findings = mock(BidFindingStore.class);
        QianfanKnowledgeService knowledge = mock(QianfanKnowledgeService.class);
        QianfanKnowledgeProperties knowledgeProps = new QianfanKnowledgeProperties(
                "http://qf.example:9000", "ak", "sk", "proj-default", "rerank-v1",
                List.of("kb-default"), 5);
        BidWritingProperties props = new BidWritingProperties(true, 60, 1024, 10, 5, 2, 50, 100, true);
        when(clauses.listBaseline("tenant_001", "prj_internal", null, 200)).thenReturn(List.of());
        when(findings.list("tenant_001", "prj_internal", null, null, null, null, "open",
                "测试投标人", null, 200)).thenReturn(List.of());
        when(knowledge.queryForTool(anyString(), anyString(), any())).thenReturn(new QueryResponse(
                "proj-default", "hybrid", List.of("kb-default"), "rerank-v1", 1,
                List.of(new KnowledgeChunk("chunk_1", "kb-default", "doc_1", "知识库示例.md",
                        "text", "知识库参考资料", 0.5, 0.8, 1, Map.of(), Map.of(), List.of(),
                        null, null))));

        BidWritingEvidence.Pack pack = new BidWritingEvidence(clauses, findings, knowledge,
                knowledgeProps, props).collect("tenant_001", "prj_internal", "wdr_1", "测试投标人",
                        "技术部分", "写作要点");

        ArgumentCaptor<QueryRequest> request = ArgumentCaptor.forClass(QueryRequest.class);
        verify(knowledge).queryForTool(eq("tenant_001"), eq("bid-writing-wdr_1"), request.capture());
        assertThat(request.getValue().projectId()).isEqualTo("proj-default");
        assertThat(request.getValue().type()).isEqualTo("hybrid");
        assertThat(request.getValue().top()).isEqualTo(2);
        assertThat(pack.kbChunks()).hasSize(1);
        assertThat(pack.kbChunks().get(0))
                .containsEntry("documentName", "知识库示例.md")
                .containsEntry("content", "知识库参考资料")
                .containsEntry("score", 0.8);
        assertThat(pack.degradedReasons()).isEmpty();
    }

    @Test
    void collectSplitsEffectiveInvalidAndMaterialEvidenceBySubject() {
        BidClauseStore clauses = mock(BidClauseStore.class);
        BidFindingStore findings = mock(BidFindingStore.class);
        QianfanKnowledgeService knowledge = mock(QianfanKnowledgeService.class);
        QianfanKnowledgeProperties knowledgeProps = new QianfanKnowledgeProperties(
                "http://qf.example:9000", "ak", "sk", "proj-default", "rerank-v1",
                List.of("kb-default"), 5);
        BidWritingProperties props = new BidWritingProperties(true, 60, 1024, 10, 5, 2, 50, 100, true);
        SupplierMaterialStore materials = mock(SupplierMaterialStore.class);
        String tenant = "tenant_001";
        String subject = "测试投标人";
        when(clauses.listBaseline(tenant, "prj_internal", null, 200)).thenReturn(List.of());
        when(findings.list(tenant, "prj_internal", null, null, null, null, "open", subject, null, 200))
                .thenReturn(List.of());
        when(knowledge.queryForTool(anyString(), anyString(), any())).thenReturn(new QueryResponse(
                "proj-default", "hybrid", List.of("kb-default"), "rerank-v1", 0, List.of()));
        LocalDate today = LocalDate.now();
        when(materials.listQualifications(tenant, subject)).thenReturn(List.of(
                qual("sql_ok", tenant, subject, "qualification", "建筑业企业资质", "D123",
                        today.minusYears(1), today.plusYears(1), "active"),
                qual("sql_expired", tenant, subject, "qualification", "已过期证书", "D456",
                        today.minusYears(2), today.minusDays(1), "active"),
                qual("sql_revoked", tenant, subject, "credit", "吊销证明", null,
                        null, null, "revoked"),
                qual("sql_draft", tenant, subject, "qualification", "草稿证书", null,
                        null, null, "draft")));
        when(materials.listChunksForEvidence(tenant, subject, 500)).thenReturn(List.of(
                new SupplierMaterialStore.Chunk("chk_1", "smat_1", "certification", "管理体系认证证书",
                        "iso9001.pdf", "kb_doc_1", subject, 0, "paragraph", "第1页",
                        "具备 ISO9001 质量管理体系认证，覆盖技术方案实施。", 30),
                new SupplierMaterialStore.Chunk("chk_2", "smat_1", "performance", "业绩案例",
                        "cases.pdf", null, subject, 1, "paragraph", "第2页",
                        "近三年完成类似项目业绩清单。", 14)));

        BidWritingEvidence.Pack pack = new BidWritingEvidence(clauses, findings, knowledge,
                knowledgeProps, props, materials).collect(tenant, "prj_internal", "wdr_2", subject,
                        "技术方案", "质量管理体系认证");

        verify(materials).listQualifications(tenant, subject);
        verify(materials).listChunksForEvidence(tenant, subject, 500);
        assertThat(pack.qualifications()).hasSize(1);
        assertThat(pack.qualifications().get(0))
                .containsEntry("name", "建筑业企业资质")
                .containsEntry("certNo", "D123")
                .containsEntry("source", "supplier_qualification");
        assertThat(pack.invalidQualifications()).hasSize(2);
        assertThat(pack.invalidQualifications())
                .extracting(item -> item.get("name"))
                .containsExactlyInAnyOrder("已过期证书", "吊销证明");
        assertThat(pack.invalidQualifications())
                .extracting(item -> item.get("reason"))
                .contains("已过有效期", "已吊销/失效");
        assertThat(pack.materialChunks()).hasSize(2);
        assertThat(pack.materialChunks().get(0))
                .containsEntry("title", "管理体系认证证书")
                .containsEntry("kbDocumentId", "kb_doc_1")
                .containsEntry("source", "supplier_material");
        assertThat(pack.assets()).isEmpty();
        assertThat(pack.summary())
                .containsEntry("qualifications", 1)
                .containsEntry("invalidQualifications", 2)
                .containsEntry("materialChunks", 2)
                .containsEntry("assets", 0);
    }
}
