package com.inloe.poc.bid.parse;

import com.inloe.poc.bid.tools.BidToolException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFStyle;
import org.apache.poi.xwpf.usermodel.XWPFStyles;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.AutoDetectParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.BodyContentHandler;
import org.apache.xmlbeans.XmlCursor;
import org.apache.xmlbeans.XmlObject;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTP;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTbl;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTcPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTVMerge;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STMerge;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 原文解析：docx/pdf/xlsx → 按文档流编号的文本块（段落/表格行/标题）。
 * docx 同时遍历段落与表格（前附表、评分办法都在表格里），剔除目录段落后用目录回填章节名与页码；
 * pdf 逐页给真实页码，表格结构不做还原；xlsx 一个工作表按一张表逐行成块。
 */
@Component
public class BidDocumentParser {

    private static final Logger log = LoggerFactory.getLogger(BidDocumentParser.class);
    private static final int MAX_TEXT_CHARS = 20_000_000;

    public BidParseResult parse(byte[] bytes, String filename, String contentType) {
        if (bytes == null || bytes.length == 0) {
            throw BidToolException.parseEmpty("文件内容为空，请重新上传");
        }
        String name = safeName(filename);
        String type = detectType(bytes, contentType);
        try {
            return switch (type) {
                case "docx" -> parseDocx(bytes, name);
                case "xlsx" -> parseXlsx(bytes, name);
                case "pdf" -> parsePdf(bytes, name);
                default -> parsePlainText(bytes, name);
            };
        } catch (BidToolException e) {
            throw e;
        } catch (Exception e) {
            log.warn("解析失败：{} {}", name, e.toString());
            throw BidToolException.parseFailed("文件解析失败（" + type + "）：" + e.getMessage());
        }
    }

    private static String detectType(byte[] bytes, String contentType) {
        if (bytes.length >= 4 && bytes[0] == '%' && bytes[1] == 'P' && bytes[2] == 'D' && bytes[3] == 'F') {
            return "pdf";
        }
        if (bytes.length >= 2 && bytes[0] == 'P' && bytes[1] == 'K') {
            String zipType = detectOoxml(bytes);
            if (zipType != null) {
                return zipType;
            }
        }
        String ct = contentType == null ? "" : contentType.toLowerCase(Locale.ROOT);
        if (ct.contains("wordprocessingml")) {
            return "docx";
        }
        if (ct.contains("spreadsheetml")) {
            return "xlsx";
        }
        if (ct.contains("pdf")) {
            return "pdf";
        }
        return "text";
    }

    private static String detectOoxml(byte[] bytes) {
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if ("word/document.xml".equals(entry.getName())) {
                    return "docx";
                }
                if ("xl/workbook.xml".equals(entry.getName())) {
                    return "xlsx";
                }
            }
        } catch (IOException ignored) {
            // 非 zip 或损坏，走文本兜底
        }
        return null;
    }

    // ---------------- docx ----------------

    /**
     * 按 body 文档流顺序产出段落/表格。POI 的 getBodyElements() 在本样本上会丢表格后的尾部正文
     * （第三章后 23 个段落到「第六章 合同样本」整段丢失），改为直接游标遍历 CTBody 子节点。
     */
    private static List<IBodyElement> bodyItems(XWPFDocument doc) {
        List<IBodyElement> items = new ArrayList<>();
        try (XmlCursor cursor = doc.getDocument().getBody().newCursor()) {
            cursor.selectPath("./*");
            while (cursor.toNextSelection()) {
                XmlObject obj = cursor.getObject();
                if (obj instanceof CTP p) {
                    items.add(new XWPFParagraph(p, doc));
                } else if (obj instanceof CTTbl t) {
                    items.add(new XWPFTable(t, doc));
                }
            }
        }
        return items;
    }

    private BidParseResult parseDocx(byte[] bytes, String name) throws IOException {
        try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(bytes))) {
            List<IBodyElement> items = bodyItems(doc);
            List<BidText.TocEntry> toc = collectToc(doc, items);
            BidText.Tracker tracker = new BidText.Tracker();
            List<BidParsedBlock> blocks = new ArrayList<>();
            int seq = 0;
            int droppedToc = 0;
            int empty = 0;
            int tables = 0;

            for (IBodyElement item : items) {
                if (item instanceof XWPFParagraph p) {
                    String style = styleName(doc, p);
                    String text = BidText.normalize(p.getText());
                    if (BidText.isTocStyle(style)) {
                        droppedToc++;
                        continue;
                    }
                    if (text.isEmpty()) {
                        empty++;
                        continue;
                    }
                    BidText.Heading heading = BidText.headingLevel(text, style);
                    String title = heading.title();
                    Integer page = null;
                    if (heading.level() == 1) {
                        BidText.TocEntry hit = BidText.matchToc(toc, title);
                        if (hit != null) {
                            title = hit.title();
                            page = hit.page();
                        }
                    }
                    if (heading.level() > 0) {
                        tracker.feed(heading.level(), title);
                    }
                    blocks.add(block(seq++, heading.level() > 0 ? "heading" : "para",
                            style.isEmpty() ? null : style, heading.level() > 0 ? heading.level() : null,
                            tracker, page, null, null, text, null, name));
                } else if (item instanceof XWPFTable table) {
                    int tableIndex = tables++;
                    List<BidParsedBlock> rows = tableBlocks(table, tracker, tableIndex, seq, name);
                    blocks.addAll(rows);
                    seq += rows.size();
                }
            }
            Map<String, Object> stats = stats(blocks, tables, droppedToc, empty);
            stats.put("doc_type", "docx");
            stats.put("pages", docxPages(doc));
            return new BidParseResult("docx", blocks, stats, tracker.tree(), tocMaps(toc));
        }
    }

    private static List<BidParsedBlock> tableBlocks(XWPFTable table, BidText.Tracker tracker,
            int tableIndex, int seqStart, String name) {
        List<BidParsedBlock> out = new ArrayList<>();
        List<XWPFTableRow> rows = table.getRows();
        List<String> prevRow = null;
        for (int ri = 0; ri < rows.size(); ri++) {
            List<String> expanded = new ArrayList<>();
            int grid = 0;
            for (XWPFTableCell cell : rows.get(ri).getTableCells()) {
                int span = gridSpan(cell);
                String text = BidText.normalize(cellText(cell));
                // 纵向合并的续表单元格本身为空，补上起始行的表头（如「技术条款评分（40分）」），
                // 否则评分表行会丢失「评分」上下文，归口时被误判成技术/强制条款
                if (isVMergeContinue(cell) && prevRow != null && grid < prevRow.size()
                        && !prevRow.get(grid).isEmpty()) {
                    text = prevRow.get(grid);
                }
                for (int k = 0; k < span; k++) {
                    expanded.add(text);
                }
                grid += span;
            }
            prevRow = expanded;
            List<String> cells = new ArrayList<>();
            String prev = null;
            for (String text : expanded) {
                // 合并单元格会横向重复出现，只保留首次
                if (!text.equals(prev)) {
                    cells.add(text);
                    prev = text;
                } else {
                    cells.add("");
                }
            }
            String line = BidText.normalize(String.join(" | ", cells.stream().filter(c -> !c.isEmpty()).toList()));
            if (line.isEmpty()) {
                continue;
            }
            out.add(block(seqStart + out.size(), "table_row", null, null, tracker, null,
                    tableIndex, ri, line, cells, name));
        }
        return out;
    }

    // 单元格内多段落直接拼接会把「1.xxx 2.yyy」粘成「xxx2.yyy」，按段落换行分隔再归一化
    private static String cellText(XWPFTableCell cell) {
        List<XWPFParagraph> paragraphs = cell.getParagraphs();
        if (paragraphs.isEmpty()) {
            return cell.getText();
        }
        StringBuilder sb = new StringBuilder();
        for (XWPFParagraph p : paragraphs) {
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(p.getText());
        }
        return sb.toString();
    }

    private static boolean isVMergeContinue(XWPFTableCell cell) {
        CTTcPr pr = cell.getCTTc().getTcPr();
        if (pr == null || !pr.isSetVMerge()) {
            return false;
        }
        CTVMerge merge = pr.getVMerge();
        return merge != null && (!merge.isSetVal() || merge.getVal() == STMerge.CONTINUE);
    }

    private static int gridSpan(XWPFTableCell cell) {
        CTTcPr pr = cell.getCTTc().getTcPr();
        if (pr == null || !pr.isSetGridSpan() || pr.getGridSpan().getVal() == null) {
            return 1;
        }
        return Math.max(1, pr.getGridSpan().getVal().intValue());
    }

    private static String styleName(XWPFDocument doc, XWPFParagraph paragraph) {
        String styleId = paragraph.getStyle();
        if (styleId == null || styleId.isBlank()) {
            return "";
        }
        XWPFStyles styles = doc.getStyles();
        if (styles != null) {
            XWPFStyle style = styles.getStyle(styleId);
            if (style != null && style.getName() != null && !style.getName().isBlank()) {
                return style.getName();
            }
        }
        return styleId;
    }

    private static List<BidText.TocEntry> collectToc(XWPFDocument doc, List<IBodyElement> items) {
        List<BidText.TocEntry> toc = new ArrayList<>();
        for (IBodyElement item : items) {
            if (!(item instanceof XWPFParagraph p)) {
                continue;
            }
            String style = styleName(doc, p);
            if (!BidText.isTocStyle(style)) {
                continue;
            }
            BidText.TocEntry entry = BidText.tocEntry(BidText.normalize(p.getText()));
            if (!entry.key().isEmpty()) {
                toc.add(entry);
            }
        }
        return toc;
    }

    private static Integer docxPages(XWPFDocument doc) {
        try {
            int pages = doc.getProperties().getExtendedProperties().getPages();
            return pages > 0 ? pages : null;
        } catch (Exception e) {
            return null;
        }
    }

    // ---------------- xlsx ----------------

    private BidParseResult parseXlsx(byte[] bytes, String name) throws IOException {
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            BidText.Tracker tracker = new BidText.Tracker();
            List<BidParsedBlock> blocks = new ArrayList<>();
            int seq = 0;
            for (int si = 0; si < workbook.getNumberOfSheets(); si++) {
                Sheet sheet = workbook.getSheetAt(si);
                tracker.feed(1, "工作表 " + sheet.getSheetName());
                int width = sheetWidth(sheet);
                for (int ri = 0; ri <= sheet.getLastRowNum(); ri++) {
                    Row row = sheet.getRow(ri);
                    if (row == null) {
                        continue;
                    }
                    List<String> cells = new ArrayList<>(width);
                    for (int ci = 0; ci < width; ci++) {
                        cells.add(cellText(row.getCell(ci)));
                    }
                    String line = BidText.normalize(String.join(" | ", cells.stream().filter(c -> !c.isEmpty()).toList()));
                    if (line.isEmpty()) {
                        continue;
                    }
                    blocks.add(block(seq++, "table_row", sheet.getSheetName(), null, tracker, null,
                            si, ri, line, cells, name));
                }
            }
            Map<String, Object> stats = stats(blocks, workbook.getNumberOfSheets(), 0, 0);
            stats.put("doc_type", "xlsx");
            stats.put("pages", null);
            return new BidParseResult("xlsx", blocks, stats, tracker.tree(), List.of());
        }
    }

    /** 与 zc/openpyxl 对齐：取单元格原值而非显示格式（千分位、百分比符号不参与文本与指纹）。 */
    private static String cellText(Cell cell) {
        if (cell == null) {
            return "";
        }
        CellType type = cell.getCellType() == CellType.FORMULA
                ? cell.getCachedFormulaResultType() : cell.getCellType();
        return switch (type) {
            case STRING -> BidText.normalize(cell.getStringCellValue());
            case NUMERIC -> BidText.normalize(numericText(cell));
            case BOOLEAN -> cell.getBooleanCellValue() ? "True" : "False";
            default -> "";
        };
    }

    private static String numericText(Cell cell) {
        if (DateUtil.isCellDateFormatted(cell)) {
            LocalDateTime date = cell.getLocalDateTimeCellValue();
            return date == null ? "" : date.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        }
        double value = cell.getNumericCellValue();
        // 整数按整数输出（openpyxl 对整数值单元格也返回 int），其余保留 Double 原样
        if (!Double.isInfinite(value) && value == Math.rint(value) && Math.abs(value) < 1e15) {
            return Long.toString((long) value);
        }
        return Double.toString(value);
    }

    private static int sheetWidth(Sheet sheet) {
        int width = 0;
        for (int ri = 0; ri <= sheet.getLastRowNum(); ri++) {
            Row row = sheet.getRow(ri);
            if (row != null) {
                width = Math.max(width, Math.max(row.getLastCellNum(), 0));
            }
        }
        return width;
    }

    // ---------------- pdf ----------------

    private BidParseResult parsePdf(byte[] bytes, String name) throws IOException {
        BidText.Tracker tracker = new BidText.Tracker();
        List<BidParsedBlock> blocks = new ArrayList<>();
        int seq = 0;
        int pages;
        try (PDDocument pdf = Loader.loadPDF(bytes)) {
            pages = pdf.getNumberOfPages();
            PDFTextStripper stripper = new PDFTextStripper();
            for (int pi = 1; pi <= pages; pi++) {
                stripper.setStartPage(pi);
                stripper.setEndPage(pi);
                String text;
                try {
                    text = stripper.getText(pdf);
                } catch (IOException e) {
                    continue;
                }
                for (String raw : text.split("\\R")) {
                    String line = BidText.normalize(raw);
                    if (line.isEmpty()) {
                        continue;
                    }
                    BidText.Heading heading = BidText.headingLevel(line, "");
                    if (heading.level() > 0) {
                        tracker.feed(heading.level(), heading.title());
                    }
                    blocks.add(block(seq++, heading.level() > 0 ? "heading" : "para", null,
                            heading.level() > 0 ? heading.level() : null, tracker, pi, null, null,
                            line, null, name));
                }
            }
        }
        Map<String, Object> stats = stats(blocks, 0, 0, 0);
        stats.put("doc_type", "pdf");
        stats.put("pages", pages);
        return new BidParseResult("pdf", blocks, stats, tracker.tree(), List.of());
    }

    // ---------------- 文本兜底（.doc/.txt/.md） ----------------

    private BidParseResult parsePlainText(byte[] bytes, String name) {
        Metadata metadata = new Metadata();
        metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, name);
        BodyContentHandler handler = new BodyContentHandler(MAX_TEXT_CHARS);
        try {
            new AutoDetectParser().parse(new ByteArrayInputStream(bytes), handler, metadata, new ParseContext());
        } catch (Exception e) {
            throw BidToolException.unsupported("暂不支持该文档类型（" + name + "）：仅支持 docx/xlsx/pdf，或含可复制文本的 doc/txt");
        }
        BidText.Tracker tracker = new BidText.Tracker();
        List<BidParsedBlock> blocks = new ArrayList<>();
        int seq = 0;
        for (String raw : handler.toString().split("\\R")) {
            String line = BidText.normalize(raw);
            if (line.isEmpty()) {
                continue;
            }
            BidText.Heading heading = BidText.headingLevel(line, "");
            if (heading.level() > 0) {
                tracker.feed(heading.level(), heading.title());
            }
            blocks.add(block(seq++, heading.level() > 0 ? "heading" : "para", null,
                    heading.level() > 0 ? heading.level() : null, tracker, null, null, null,
                    line, null, name));
        }
        Map<String, Object> stats = stats(blocks, 0, 0, 0);
        stats.put("doc_type", "text");
        stats.put("pages", null);
        return new BidParseResult("text", blocks, stats, tracker.tree(), List.of());
    }

    // ---------------- 公共 ----------------

    private static BidParsedBlock block(int seq, String kind, String style, Integer level,
            BidText.Tracker tracker, Integer page, Integer tableIndex, Integer rowIndex,
            String text, List<String> cells, String name) {
        String chapter = tracker.chapter();
        String section = tracker.section();
        return new BidParsedBlock(seq, kind, style, level, chapter, section, page, tableIndex, rowIndex,
                text, text.codePointCount(0, text.length()), cells, BidText.fingerprint(text),
                BidText.buildLocator(name, chapter, section, seq, page, tableIndex, rowIndex));
    }

    private static Map<String, Object> stats(List<BidParsedBlock> blocks, int tables,
            int tocDropped, int emptyDropped) {
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("paragraph_blocks", blocks.stream().filter(b -> "para".equals(b.kind())).count());
        stats.put("heading_blocks", blocks.stream().filter(b -> "heading".equals(b.kind())).count());
        stats.put("table_row_blocks", blocks.stream().filter(b -> "table_row".equals(b.kind())).count());
        stats.put("tables", tables);
        stats.put("toc_dropped", tocDropped);
        stats.put("empty_dropped", emptyDropped);
        stats.put("chars_total", blocks.stream().mapToInt(BidParsedBlock::charCount).sum());
        stats.put("chars_table", blocks.stream().filter(b -> "table_row".equals(b.kind()))
                .mapToInt(BidParsedBlock::charCount).sum());
        return stats;
    }

    private static List<Map<String, Object>> tocMaps(List<BidText.TocEntry> toc) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (BidText.TocEntry entry : toc) {
            if (entry.page() == null) {
                continue;
            }
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("title", entry.title());
            map.put("page", entry.page());
            out.add(map);
        }
        return out;
    }

    private static String safeName(String filename) {
        if (filename == null || filename.isBlank()) {
            return "文档";
        }
        String normalized = filename.replace('\\', '/');
        return normalized.substring(normalized.lastIndexOf('/') + 1);
    }
}
