package com.inloe.poc.pricematch;
import static org.junit.jupiter.api.Assertions.*;
import java.io.ByteArrayOutputStream;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
/** PDF 附件价格表五段表尾（数量 税前单价 税率% 含税单价 合价）抽取，Boss 2026-12-31 实测漏抽回归。 */
class ContractExtractorPdfTest {
  byte[] pdf(String... lines) throws Exception {
    try (PDDocument d = new PDDocument(); ByteArrayOutputStream o = new ByteArrayOutputStream()) {
      PDPage page = new PDPage(); d.addPage(page);
      try (PDPageContentStream cs = new PDPageContentStream(d, page)) {
        cs.beginText();
        cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 10);
        cs.newLineAtOffset(40, 750);
        for (String l : lines) { cs.showText(l); cs.newLineAtOffset(0, -16); }
        cs.endText();
      }
      d.save(o); return o.toByteArray();
    }
  }
  @Test void taxTailExtracts() throws Exception {
    // ASCII 模拟五段尾结构（中文品名解析由 parsePdfHead 单测覆盖）
    var r = ContractExtractor.extractPdf(pdf(
      "1 valve DN80 pcs 2.00 634.40 13.00% 716.88 1433.75",
      "2 valve DN65 pcs 13.00 613.94 13.00% 693.75 9018.75",
      "contract text padding padding padding padding padding padding"));
    assertEquals(2, r.rows().size());
    assertEquals(0, new java.math.BigDecimal("634.40").compareTo(r.rows().get(0).priceExTax()));
    assertEquals(0, new java.math.BigDecimal("0.13").compareTo(r.rows().get(0).taxRate()));
    assertTrue(r.rows().get(0).anomaly().startsWith("PDF"));
  }
  @Test void parseHeadChinese() {
    var p = ContractExtractor.parsePdfHead("17 铸钢闸阀 DN80 个");
    assertEquals("铸钢闸阀", p[0]); assertEquals("DN80", p[1]); assertEquals("个", p[3]);
    var q = ContractExtractor.parsePdfHead("5 角阀 DN15 个 箭牌");
    assertEquals("角阀", q[0]); assertEquals("箭牌", q[2]); assertEquals("个", q[3]);
  }
  @Test void noPriceRowsDiagnosticNotSilent() throws Exception {
    var r = ContractExtractor.extractPdf(pdf(
      "this contract has plenty of text but no price table rows at all here",
      "more contract clauses and terms without any numeric price tail lines"));
    assertEquals(1, r.rows().size());
    assertTrue(r.rows().get(0).anomaly().contains("未识别到价格行"));
  }
}
