package com.inloe.poc.bid;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.inloe.poc.bid.parse.BidDocumentParser;
import com.inloe.poc.bid.parse.BidDocumentSource;
import com.inloe.poc.bid.parse.BidParseResult;
import com.inloe.poc.bid.parse.BidParsedBlock;
import com.inloe.poc.bid.tools.BidToolException;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

class BidParseServiceTest {

    private final BidDocumentRepository documents = mock(BidDocumentRepository.class);
    private final BidBlockStore blocks = mock(BidBlockStore.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<BidDocumentSource> sourceProvider = mock(ObjectProvider.class);
    private final BidDocumentParser parser = mock(BidDocumentParser.class);
    private final BidDocumentSource source = mock(BidDocumentSource.class);

    private BidParseService service;

    @BeforeEach
    void setUp() {
        service = new BidParseService(documents, blocks, sourceProvider, parser);
    }

    @Test
    void parseRejectsDocumentNotReady() {
        when(documents.find("t1", "p1", "doc_1")).thenReturn(Optional.of(view("PARSING", "STORED")));

        assertThatThrownBy(() -> service.parse("t1", "p1", "doc_1"))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.DOCUMENT_NOT_READY));
        verify(source, never()).read(any());
    }

    @Test
    void parseRequiresObjectStorage() {
        when(documents.find("t1", "p1", "doc_1")).thenReturn(Optional.of(view("READY", "STORED")));
        when(sourceProvider.getIfAvailable()).thenReturn(null);

        assertThatThrownBy(() -> service.parse("t1", "p1", "doc_1"))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.STORAGE_UNAVAILABLE));
    }

    @Test
    void emptyParseMarksFailed() {
        when(documents.find("t1", "p1", "doc_1")).thenReturn(Optional.of(view("READY", "STORED")));
        when(sourceProvider.getIfAvailable()).thenReturn(source);
        when(source.read(any())).thenReturn(new byte[] {1});
        when(parser.parse(any(), anyString(), any())).thenReturn(
                new BidParseResult("docx", List.of(), Map.of("pages", 1), List.of(), List.of()));

        assertThatThrownBy(() -> service.parse("t1", "p1", "doc_1"))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.PARSE_EMPTY));
        verify(documents).markParseStatus("doc_1", "FAILED", "无可用文本块", null);
        verify(blocks, never()).replaceBlocks(anyString(), anyString(), anyString(), anyList());
    }

    @Test
    void successfulParseReplacesBlocksAndMarksParsed() {
        when(documents.find("t1", "p1", "doc_1")).thenReturn(Optional.of(view("READY", "STORED")));
        when(sourceProvider.getIfAvailable()).thenReturn(source);
        when(source.read(any())).thenReturn(new byte[] {1});
        BidParsedBlock block = new BidParsedBlock(0, "para", null, null, null, null, 1, null, null,
                "正文", 2, null, "hash", "loc");
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("pages", 3);
        when(parser.parse(any(), anyString(), any())).thenReturn(
                new BidParseResult("pdf", List.of(block), stats, List.of(), List.of()));
        when(blocks.replaceBlocks("t1", "p1", "doc_1", List.of(block))).thenReturn(1);

        Map<String, Object> result = service.parse("t1", "p1", "doc_1");

        assertThat(result).containsEntry("documentId", "doc_1")
                .containsEntry("parseStatus", "PARSED")
                .containsEntry("blockCount", 1)
                .containsEntry("pageCount", 3);
        verify(documents).markParseStatus("doc_1", "PARSING", null, null);
        verify(documents).markParseStatus("doc_1", "PARSED", null, 3);
    }

    @Test
    void parseFailureMarksFailedBeforeRethrow() {
        when(documents.find("t1", "p1", "doc_1")).thenReturn(Optional.of(view("READY", "STORED")));
        when(sourceProvider.getIfAvailable()).thenReturn(source);
        when(source.read(any())).thenReturn(new byte[] {1});
        when(parser.parse(any(), anyString(), any())).thenThrow(BidToolException.parseFailed("坏文件"));

        assertThatThrownBy(() -> service.parse("t1", "p1", "doc_1"))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.PARSE_FAILED));
        verify(documents).markParseStatus("doc_1", "FAILED", "坏文件", null);
    }

    @Test
    void registerRequiresExactlyOneIdentifier() {
        assertThatThrownBy(() -> service.register("t1", "p1", null, null, "tender", null, null))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.PARAM_INVALID));
        assertThatThrownBy(() -> service.register("t1", "p1", "doc_1", "file_1", "tender", null, null))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.PARAM_INVALID));
    }

    @Test
    void registerBidRequiresSubject() {
        assertThatThrownBy(() -> service.register("t1", "p1", "doc_1", null, "bid", null, null))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.PARAM_INVALID));
    }

    @Test
    void registerUpdatesKindAndSubject() {
        when(documents.find("t1", "p1", "doc_1")).thenReturn(Optional.of(view("READY", "STORED")));
        when(documents.register("t1", "p1", "doc_1", "bid", "甲公司", "V2.0")).thenReturn(1);

        Map<String, Object> result = service.register("t1", "p1", "doc_1", null, "bid", "甲公司", "V2.0");

        assertThat(result).containsKey("document");
        verify(documents).register("t1", "p1", "doc_1", "bid", "甲公司", "V2.0");
    }

    @Test
    void registerResolvesRuntimeFileId() {
        BidDocumentView view = view("READY", "STORED");
        when(documents.findByRuntimeFileId("t1", "p1", "file_9")).thenReturn(Optional.of(view));
        when(documents.find("t1", "p1", "doc_1")).thenReturn(Optional.of(view));
        when(documents.register(eq("t1"), eq("p1"), eq("doc_1"), eq("boq"), eq("乙公司"), isNull()))
                .thenReturn(1);

        service.register("t1", "p1", null, "file_9", "boq", "乙公司", null);

        verify(documents).register("t1", "p1", "doc_1", "boq", "乙公司", null);
    }

    private static BidDocumentView view(String status, String parseStatus) {
        return new BidDocumentView("doc_1", "t1", "p1", "招标文件.docx", "tender", null, "V1.0",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document", 1024,
                "hash", "t1/p1/incoming/doc_1/招标文件.docx", status, parseStatus, 0, null,
                LocalDateTime.now());
    }
}
