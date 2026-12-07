package com.inloe.poc.bid.parse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.inloe.poc.bid.tools.BidToolException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.junit.jupiter.api.Test;

class BidDocumentParserTest {

    private final BidDocumentParser parser = new BidDocumentParser();

    @Test
    void docxEmitsParagraphsAndTableRowsInStreamOrder() throws IOException {
        BidParseResult result = parser.parse(docx(), "招标文件.docx", null);

        assertThat(result.docType()).isEqualTo("docx");
        assertThat(result.blocks()).extracting(BidParsedBlock::kind)
                .containsExactly("heading", "para", "table_row", "table_row");
        assertThat(result.blocks()).extracting(BidParsedBlock::seq).containsExactly(0, 1, 2, 3);
        assertThat(result.blocks().get(0).chapter()).isEqualTo("第一章 总则");
        assertThat(result.blocks().get(2).chapter()).isEqualTo("第一章 总则");
        assertThat(result.blocks().get(2).tableIndex()).isZero();
        assertThat(result.blocks().get(3).rowIndex()).isEqualTo(1);
        assertThat(result.blocks().get(2).locator()).contains("表T0行0").contains("块#2");
        assertThat(result.stats()).containsEntry("tables", 1)
                .containsEntry("table_row_blocks", 2L)
                .containsEntry("heading_blocks", 1L);
    }

    @Test
    void xlsxTreatsEachSheetAsTableAndKeepsRawCellValues() throws IOException {
        BidParseResult result = parser.parse(xlsx(), "报价清单.xlsx", null);

        assertThat(result.docType()).isEqualTo("xlsx");
        assertThat(result.blocks()).hasSize(4);
        assertThat(result.blocks()).extracting(BidParsedBlock::kind)
                .containsOnly("table_row");
        assertThat(result.blocks()).extracting(BidParsedBlock::tableIndex)
                .containsExactly(0, 0, 0, 1);
        assertThat(result.blocks().get(0).chapter()).isEqualTo("工作表 报价表");
        assertThat(result.blocks().get(0).text()).isEqualTo("合并标题");
        assertThat(result.blocks().get(0).cells()).containsExactly("合并标题", "", "", "", "", "");
        assertThat(result.blocks().get(2).text())
                .isEqualTo("投标保证金 | 100000 | 0.5 | 2026-12-07 00:00:00 | True | 2");
        assertThat(result.blocks().get(2).locator())
                .contains("工作表 报价表").contains("表T0行2").contains("块#2");
        assertThat(result.blocks().get(3).chapter()).isEqualTo("工作表 第二表");
        assertThat(result.blocks().get(3).rowIndex()).isZero();
        assertThat(result.stats()).containsEntry("tables", 2)
                .containsEntry("table_row_blocks", 4L);
    }

    @Test
    void pdfReportsRealPageNumber() throws IOException {
        BidParseResult result = parser.parse(pdf(), "公告.pdf", "application/pdf");

        assertThat(result.docType()).isEqualTo("pdf");
        assertThat(result.blocks()).isNotEmpty();
        assertThat(result.blocks().get(0).page()).isEqualTo(1);
        assertThat(result.stats()).containsEntry("pages", 1);
    }

    @Test
    void plainTextFallsBackToLineBlocks() {
        byte[] bytes = "第一章 总则\n投标人应当具备独立法人资格。".getBytes(StandardCharsets.UTF_8);
        BidParseResult result = parser.parse(bytes, "说明.txt", "text/plain");

        assertThat(result.docType()).isEqualTo("text");
        assertThat(result.blocks()).extracting(BidParsedBlock::kind).containsExactly("heading", "para");
    }

    @Test
    void emptyBytesAreRejected() {
        assertThatThrownBy(() -> parser.parse(new byte[0], "空.docx", null))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.PARSE_EMPTY));
    }

    private static byte[] docx() throws IOException {
        try (XWPFDocument doc = new XWPFDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            XWPFParagraph chapter = doc.createParagraph();
            chapter.createRun().setText("第一章 总则");
            XWPFParagraph body = doc.createParagraph();
            body.createRun().setText("投标人应当具备独立法人资格。");
            XWPFTable table = doc.createTable(2, 2);
            table.getRow(0).getCell(0).setText("项目");
            table.getRow(0).getCell(1).setText("要求");
            table.getRow(1).getCell(0).setText("资格");
            table.getRow(1).getCell(1).setText("独立法人");
            doc.write(out);
            return out.toByteArray();
        }
    }

    private static byte[] xlsx() throws IOException {
        try (XSSFWorkbook workbook = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = workbook.createSheet("报价表");
            sheet.addMergedRegion(new CellRangeAddress(0, 0, 0, 1));
            sheet.createRow(0).createCell(0).setCellValue("合并标题");

            Row header = sheet.createRow(1);
            String[] titles = {"项目", "金额", "比例", "日期", "有效", "公式"};
            for (int i = 0; i < titles.length; i++) {
                header.createCell(i).setCellValue(titles[i]);
            }

            CellStyle dateStyle = workbook.createCellStyle();
            dateStyle.setDataFormat(workbook.createDataFormat().getFormat("yyyy-mm-dd"));
            CellStyle percentStyle = workbook.createCellStyle();
            percentStyle.setDataFormat(workbook.createDataFormat().getFormat("0%"));

            Row row = sheet.createRow(2);
            row.createCell(0).setCellValue("投标保证金");
            row.createCell(1).setCellValue(100000);
            row.createCell(2).setCellValue(0.5);
            row.getCell(2).setCellStyle(percentStyle);
            row.createCell(3).setCellValue(java.time.LocalDate.of(2026, 12, 7));
            row.getCell(3).setCellStyle(dateStyle);
            row.createCell(4).setCellValue(true);
            row.createCell(5).setCellFormula("1+1");
            workbook.getCreationHelper().createFormulaEvaluator().evaluateAll();

            sheet.createRow(3);
            Sheet second = workbook.createSheet("第二表");
            second.createRow(0).createCell(0).setCellValue("第二表数据");

            workbook.write(out);
            return out.toByteArray();
        }
    }

    private static byte[] pdf() throws IOException {
        try (PDDocument pdf = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage();
            pdf.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(pdf, page)) {
                cs.beginText();
                cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                cs.newLineAtOffset(50, 700);
                cs.showText("Tender notice 2026");
                cs.endText();
            }
            pdf.save(out);
            return out.toByteArray();
        }
    }
}
