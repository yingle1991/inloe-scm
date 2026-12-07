package com.inloe.poc.bid;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.inloe.poc.bid.response.BidEvidenceBlock;
import com.inloe.poc.bid.tools.BidToolException;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class BidReviewServiceTest {

    private final BidDocumentRepository documents = mock(BidDocumentRepository.class);
    private final BidBlockStore blocks = mock(BidBlockStore.class);
    private final BidClauseStore clauses = mock(BidClauseStore.class);
    private final BidFindingStore findings = mock(BidFindingStore.class);
    private final BidReviewService service = new BidReviewService(documents, blocks, clauses, findings);

    @Test
    void bidderListMarksReadyWhenAnyVolumeParsed() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("subject", "北京示例科技有限公司");
        row.put("doc_count", 2L);
        row.put("document_ids", "doc_1,doc_2");
        row.put("stored_count", 1L);
        row.put("parsed", 1L);
        row.put("categorized", 0L);
        row.put("failed", 0L);
        row.put("blocks", 120L);
        when(documents.listBidders("t1", "p1")).thenReturn(List.of(row));

        Map<String, Object> result = service.bidderList("t1", "p1");

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> bidders = (List<Map<String, Object>>) result.get("bidders");
        assertThat(bidders).hasSize(1);
        assertThat(bidders.get(0)).containsEntry("docCount", 2L).containsEntry("stored", 1L)
                .containsEntry("ready", true);
        assertThat(bidders.get(0).get("documentIds")).asList().containsExactly("doc_1", "doc_2");
    }

    @Test
    void responseCheckJudgesBundleAndResetsMachineFindings() {
        when(documents.listBySubject("t1", "p1", "北京示例科技有限公司", 200))
                .thenReturn(List.of(doc("doc_1", "bid", "PARSED"), doc("doc_2", "tender", "PARSED")));
        when(clauses.listBaseline("t1", "p1", null, 1000)).thenReturn(List.of(clause()));
        when(blocks.listForResponse("t1", "p1", List.of("doc_1"), 6000))
                .thenReturn(List.of(new BidEvidenceBlock(1, "doc_1", "para",
                        "我方已提供营业执照复印件，详见附件一。", "资格声明", "1.1", 2, "loc", "hash")));
        when(findings.resetFindings("t1", "p1", "A05", "北京示例科技有限公司", false)).thenReturn(2);

        Map<String, Object> result = service.responseCheck("t1", "p1",
                "北京示例科技有限公司", null, true, 1000);

        assertThat(result).containsEntry("subject", "北京示例科技有限公司")
                .containsEntry("clausesChecked", 1).containsEntry("evidenceBlocks", 1)
                .containsEntry("removedPrevious", 2);
        assertThat(result.get("byVerdict")).asList()
                .anySatisfy(r -> assertThat((Map<String, Object>) r)
                        .containsEntry("verdict", "supported").containsEntry("count", 1));
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Map<String, Object>>> cap = ArgumentCaptor.forClass(List.class);
        verify(findings).addFindings(eq("t1"), eq("p1"), cap.capture());
        List<Map<String, Object>> items = cap.getValue();
        assertThat(items).hasSize(1);
        assertThat(items.get(0)).containsEntry("verdict", "supported").containsEntry("checkCode", "A05");
    }

    @Test
    void responseCheckPassesCategoryFilterToStore() {
        when(documents.listBySubject("t1", "p1", "北京示例科技有限公司", 200))
                .thenReturn(List.of(doc("doc_1", "bid", "PARSED")));
        when(clauses.listBaseline("t1", "p1", "qualification", 50)).thenReturn(List.of(clause()));
        when(blocks.listForResponse("t1", "p1", List.of("doc_1"), 6000))
                .thenReturn(List.of(new BidEvidenceBlock(1, "doc_1", "para", "无关文本。",
                        null, null, 1, "loc", "hash")));

        service.responseCheck("t1", "p1", "北京示例科技有限公司", "qualification", true, 50);

        verify(clauses).listBaseline("t1", "p1", "qualification", 50);
    }

    @Test
    void responseCheckRejectsEmptyTextLayer() {
        when(documents.listBySubject("t1", "p1", "北京示例科技有限公司", 200))
                .thenReturn(List.of(doc("doc_1", "bid", "PARSED")));
        when(clauses.listBaseline("t1", "p1", null, 1000)).thenReturn(List.of(clause()));
        when(blocks.listForResponse("t1", "p1", List.of("doc_1"), 6000)).thenReturn(List.of());

        assertThatThrownBy(() -> service.responseCheck("t1", "p1",
                "北京示例科技有限公司", null, true, 1000))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.PARSE_EMPTY));
    }

    @Test
    void responseCheckRejectsMissingSubjectPool() {
        when(documents.listBySubject("t1", "p1", "查无此人", 200)).thenReturn(List.of());

        assertThatThrownBy(() -> service.responseCheck("t1", "p1", "查无此人", null, true, 1000))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.PARAM_INVALID));
    }

    @Test
    void responseCheckRejectsUnparsedPool() {
        when(documents.listBySubject("t1", "p1", "北京示例科技有限公司", 200))
                .thenReturn(List.of(doc("doc_1", "bid", "FAILED")));

        assertThatThrownBy(() -> service.responseCheck("t1", "p1",
                "北京示例科技有限公司", null, true, 1000))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.PARAM_INVALID));
    }

    private static BidDocumentView doc(String id, String kind, String parseStatus) {
        return new BidDocumentView(id, "t1", "p1", id + ".docx", kind,
                "bid".equals(kind) ? "北京示例科技有限公司" : null, "V1", "application/pdf",
                512, "hash", "t1/p1/" + id, "READY", parseStatus, 0, null, LocalDateTime.now());
    }

    private static Map<String, Object> clause() {
        Map<String, Object> clause = new LinkedHashMap<>();
        clause.put("clauseId", "clc_1");
        clause.put("title", "营业执照");
        clause.put("body", "投标人须提供营业执照。");
        clause.put("category", "qualification");
        clause.put("enabled", true);
        return clause;
    }
}
