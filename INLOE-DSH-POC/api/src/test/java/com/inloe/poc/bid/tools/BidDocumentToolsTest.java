package com.inloe.poc.bid.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.inloe.poc.bid.BidBlockStore;
import com.inloe.poc.bid.BidDocumentRepository;
import com.inloe.poc.bid.BidDocumentView;
import com.inloe.poc.bid.BidParseService;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class BidDocumentToolsTest {

    private final BidDocumentRepository documents = mock(BidDocumentRepository.class);
    private final BidBlockStore blocks = mock(BidBlockStore.class);
    private final BidParseService parseService = mock(BidParseService.class);

    @Test
    void listClampsLimitAndMapsDocuments() {
        when(documents.list("t1", "p1", null, null, 200)).thenReturn(List.of(view()));
        BidDocumentListTool tool = new BidDocumentListTool(documents);

        Map<String, Object> result = tool.execute(
                new BidToolContext("t1", "p1", "task_1", "viewer"), Map.of("limit", 1000));

        assertThat(result).containsEntry("count", 1);
        assertThat(result.get("documents")).asList().hasSize(1);
        verify(documents).list("t1", "p1", null, null, 200);
    }

    @Test
    void listRequiresProjectBinding() {
        BidDocumentListTool tool = new BidDocumentListTool(documents);
        assertThatThrownBy(() -> tool.execute(
                new BidToolContext("t1", null, "task_1", "viewer"), Map.of()))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.PARAM_INVALID));
    }

    @Test
    void blockListClampsPagingAndPassesFilters() {
        Map<String, Object> page = new LinkedHashMap<>();
        page.put("total", 0L);
        page.put("offset", 0);
        page.put("limit", 500);
        page.put("blocks", List.of());
        when(blocks.query("t1", "p1", "doc_1", "table_row", "总则", "保证金", 0, 500))
                .thenReturn(page);
        when(documents.find("t1", "p1", "doc_1")).thenReturn(java.util.Optional.of(view()));
        BidBlockListTool tool = new BidBlockListTool(blocks, documents);

        Map<String, Object> result = tool.execute(new BidToolContext("t1", "p1", "task_1", "analyst"),
                Map.of("documentId", "doc_1", "kind", "table_row", "chapter", "总则",
                        "query", "保证金", "offset", -5, "limit", 1000));

        assertThat(result).containsEntry("total", 0L).containsEntry("offset", 0)
                .containsEntry("limit", 500);
        verify(blocks).query("t1", "p1", "doc_1", "table_row", "总则", "保证金", 0, 500);
    }

    @Test
    void parseToolRequiresDocumentId() {
        BidDocumentParseTool tool = new BidDocumentParseTool(parseService);
        assertThatThrownBy(() -> tool.execute(
                new BidToolContext("t1", "p1", "task_1", "analyst"), Map.of()))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.PARAM_INVALID));
    }

    @Test
    void parseAndRegisterExposeExpectedLevels() {
        BidDocumentParseTool parseTool = new BidDocumentParseTool(parseService);
        BidDocumentRegisterTool registerTool = new BidDocumentRegisterTool(parseService);
        assertThat(parseTool.spec().level()).isEqualTo(BidToolLevel.T3);
        assertThat(registerTool.spec().level()).isEqualTo(BidToolLevel.T2);
        assertThat(registerTool.spec().param("kind").required()).isTrue();
        assertThat(registerTool.spec().name()).isEqualTo("inloe_bid_document_register");
    }

    @Test
    void parseToolDelegatesWithProjectScope() {
        when(parseService.parse("t1", "p1", "doc_1"))
                .thenReturn(Map.of("documentId", "doc_1", "parseStatus", "PARSED"));
        BidDocumentParseTool tool = new BidDocumentParseTool(parseService);

        Map<String, Object> result = tool.execute(
                new BidToolContext("t1", "p1", "task_1", "analyst"), Map.of("documentId", "doc_1"));

        assertThat(result).containsEntry("parseStatus", "PARSED");
        verify(parseService).parse("t1", "p1", "doc_1");
    }

    private static BidDocumentView view() {
        return new BidDocumentView("doc_1", "t1", "p1", "招标文件.docx", "tender", null, "V1.0",
                "application/pdf", 512, "hash", "t1/p1/incoming/doc_1/a.docx", "READY", "STORED",
                0, null, LocalDateTime.now());
    }
}
