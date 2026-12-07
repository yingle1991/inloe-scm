package com.inloe.poc.bid.export;

import static org.assertj.core.api.Assertions.assertThat;

import com.inloe.poc.bid.BidDocumentView;
import java.io.ByteArrayInputStream;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.Test;

class BidReportDocumentTest {

    @Test
    void buildsSectionsAndDeclaresEmptyCategory() throws Exception {
        BidDocumentView tender = new BidDocumentView("doc_1", "t1", "p1", "招标文件.docx", "tender",
                null, "V1.0", "application/pdf", 1024, "abcdef0123456789", "t1/p1/doc_1",
                "READY", "PARSED", 10, null, LocalDateTime.now());
        List<Map<String, Object>> clauses = List.of(
                clause("disqualify", "1.1", "未盖章视为无效"),
                clause("format", "2.1", "正本一份副本两份"));
        Map<String, Object> matrix = Map.of(
                "categories", List.of(Map.of("category", "disqualify", "label", "废标红线", "total", 1)),
                "themes", List.of(Map.of("label", "评审与否决", "total", 1,
                        "cells", Map.of("disqualify", 1))),
                "grandTotal", 1);
        List<Map<String, Object>> summary = List.of(
                Map.of("category", "disqualify", "label", "废标红线", "count", 1),
                Map.of("category", "qualification", "label", "资格要求", "count", 0));

        byte[] raw = BidReportDocument.build("滨江项目", "project_001", List.of(tender), clauses,
                Map.of("doc_1", 120), matrix, summary, Map.of("total", 0));

        try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(raw))) {
            String text = String.join("\n", doc.getParagraphs().stream()
                    .map(p -> p.getText() == null ? "" : p.getText()).toList());
            assertThat(text).contains("招标文件解读报告")
                    .contains("生成时间")
                    .contains("本项目共 0 条由模型消歧兜底")
                    .contains("本文件未识别到该类要求")
                    .contains("证据局限");
            assertThat(doc.getTables()).hasSize(6);
            assertThat(doc.getTables().get(0).getRow(1).getCell(0).getText()).isEqualTo("招标文件.docx");
            assertThat(doc.getTables().get(0).getRow(1).getCell(3).getText()).isEqualTo("120");
        }
    }

    private static Map<String, Object> clause(String category, String code, String title) {
        Map<String, Object> clause = new LinkedHashMap<>();
        clause.put("clauseId", "clc_" + code);
        clause.put("documentId", "doc_1");
        clause.put("category", category);
        clause.put("theme", "format_sign");
        clause.put("code", code);
        clause.put("title", title);
        clause.put("body", title + "，正文");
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
