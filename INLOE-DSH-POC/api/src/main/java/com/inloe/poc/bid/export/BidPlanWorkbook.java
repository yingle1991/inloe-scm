package com.inloe.poc.bid.export;

import static com.inloe.poc.bid.export.BidExportSupport.COLUMNS;
import static com.inloe.poc.bid.export.BidExportSupport.WIDTHS;
import static com.inloe.poc.bid.export.BidExportSupport.cut;
import static com.inloe.poc.bid.export.BidExportSupport.intOf;
import static com.inloe.poc.bid.export.BidExportSupport.locatorLine;
import static com.inloe.poc.bid.export.BidExportSupport.str;

import com.inloe.poc.bid.BidConstants;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.VerticalAlignment;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFCellStyle;
import org.apache.poi.xssf.usermodel.XSSFColor;
import org.apache.poi.xssf.usermodel.XSSFFont;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

/**
 * Excel 分派清单：概览 + 全量分派 + 按类别工作表 + 双维矩阵。
 * 每个数字都从 clause/finding 表现算，导出层不调模型。
 */
public final class BidPlanWorkbook {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final int[] WRAP_COLUMNS = {5, 6, 8, 11, 12};

    private BidPlanWorkbook() {
    }

    public static byte[] build(String projectName, String projectCode,
            List<Map<String, Object>> clauses,
            Map<String, Map<String, Object>> findings,
            Map<String, Object> matrix,
            List<Map<String, Object>> summary) {
        try (XSSFWorkbook workbook = new XSSFWorkbook();
                ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Styles styles = new Styles(workbook);
            overview(workbook, styles, projectName, projectCode, clauses, summary);

            Sheet all = workbook.createSheet("分派清单");
            writeRows(all, styles, clauses, findings);
            categorySheets(workbook, styles, clauses, findings);
            if (matrix != null && matrix.get("themes") instanceof List<?> themes && !themes.isEmpty()) {
                matrixSheet(workbook, styles, matrix);
            }
            workbook.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("生成分派清单失败", e);
        }
    }

    public static int sheetCount(byte[] xlsx) {
        try (XSSFWorkbook workbook = new XSSFWorkbook(new java.io.ByteArrayInputStream(xlsx))) {
            return workbook.getNumberOfSheets();
        } catch (IOException e) {
            throw new IllegalStateException("读取分派清单失败", e);
        }
    }

    private static void overview(XSSFWorkbook workbook, Styles styles, String projectName,
            String projectCode, List<Map<String, Object>> clauses, List<Map<String, Object>> summary) {
        Sheet sheet = workbook.createSheet("概览");
        List<Object[]> rows = new ArrayList<>();
        rows.add(new Object[] {"项目", projectName});
        rows.add(new Object[] {"项目编号", projectCode});
        rows.add(new Object[] {"导出时间", LocalDateTime.now().format(TIME)});
        rows.add(new Object[] {"条款总数（纳入审查）", clauses.size()});
        rows.add(new Object[] {"AI 归口待复核", clauses.stream()
                .filter(c -> "llm_assist".equals(c.get("method"))).count()});
        rows.add(new Object[] {"已人工改判", clauses.stream()
                .filter(c -> "manual".equals(c.get("method"))).count()});
        for (Map<String, Object> item : summary == null ? List.<Map<String, Object>>of() : summary) {
            rows.add(new Object[] {str(item.get("label")), intOf(item.get("count"))});
        }
        int index = 0;
        for (Object[] values : rows) {
            Row row = sheet.createRow(index++);
            row.createCell(0).setCellValue(str(values[0]));
            Cell second = row.createCell(1);
            if (values[1] instanceof Number number) {
                second.setCellValue(number.doubleValue());
            } else {
                second.setCellValue(str(values[1]));
            }
        }
        if (sheet.getRow(0) != null && sheet.getRow(0).getCell(0) != null) {
            sheet.getRow(0).getCell(0).setCellStyle(styles.overviewTitle);
        }
        sheet.setColumnWidth(0, 26 * 256);
        sheet.setColumnWidth(1, 34 * 256);
    }

    private static void categorySheets(XSSFWorkbook workbook, Styles styles,
            List<Map<String, Object>> clauses, Map<String, Map<String, Object>> findings) {
        for (String[] spec : BidExportSupport.PLAN_SHEETS) {
            List<Map<String, Object>> items = clauses.stream()
                    .filter(c -> spec[0].equals(c.get("category")))
                    .toList();
            Sheet sheet = workbook.createSheet(spec[1]);
            writeRows(sheet, styles, items, findings);
        }
    }

    private static void writeRows(Sheet sheet, Styles styles, List<Map<String, Object>> clauses,
            Map<String, Map<String, Object>> findings) {
        Row header = sheet.createRow(0);
        for (int i = 0; i < COLUMNS.length; i++) {
            Cell cell = header.createCell(i);
            cell.setCellValue(COLUMNS[i]);
            cell.setCellStyle(styles.header);
        }
        for (int i = 0; i < WIDTHS.length; i++) {
            sheet.setColumnWidth(i, Math.min(255, WIDTHS[i]) * 256);
        }
        sheet.createFreezePane(0, 1);

        List<Map<String, Object>> sorted = new ArrayList<>(clauses);
        sorted.sort(Comparator
                .comparingInt((Map<String, Object> c) -> intOf(c.get("seq")))
                .thenComparing(c -> str(c.get("code"))));
        int index = 1;
        for (Map<String, Object> clause : sorted) {
            Row row = sheet.createRow(index);
            String theme = str(clause.get("theme"));
            if (theme.isEmpty()) {
                theme = "unclassified";
            }
            String category = str(clause.get("category"));
            Object[] values = {
                    index,
                    str(clause.get("code")),
                    BidConstants.THEME_LABELS.getOrDefault(theme, theme),
                    BidConstants.CATEGORY_LABELS.getOrDefault(category, category),
                    BidExportSupport.methodLabel(clause.get("method")),
                    cut(str(clause.get("title")), 500),
                    cut(str(clause.get("body")), 800),
                    BidExportSupport.role(theme),
                    BidExportSupport.materials(theme),
                    "",
                    BidExportSupport.judge(findings, clause.get("clauseId")),
                    locatorLine(clause),
                    str(clause.get("locator")),
                    cut(str(clause.get("sourceHash")), 10)};
            for (int i = 0; i < values.length; i++) {
                Cell cell = row.createCell(i);
                if (values[i] instanceof Number number) {
                    cell.setCellValue(number.doubleValue());
                } else {
                    cell.setCellValue(str(values[i]));
                }
                cell.setCellStyle(styles.wrap[i] ? styles.bodyWrap : styles.body);
                if (category.equals("disqualify") && (i == 3 || i == 5)) {
                    cell.setCellStyle(styles.danger);
                }
            }
            index++;
        }
        if (sheet.getLastRowNum() > 0) {
            sheet.setAutoFilter(new CellRangeAddress(0, sheet.getLastRowNum(), 0, COLUMNS.length - 1));
        }
    }

    @SuppressWarnings("unchecked")
    private static void matrixSheet(XSSFWorkbook workbook, Styles styles, Map<String, Object> matrix) {
        Sheet sheet = workbook.createSheet("双维矩阵");
        List<Map<String, Object>> categories = (List<Map<String, Object>>) matrix.get("categories");
        List<Map<String, Object>> themes = (List<Map<String, Object>>) matrix.get("themes");
        Row header = sheet.createRow(0);
        header.createCell(0).setCellValue("主题 \\ 类别");
        for (int i = 0; i < categories.size(); i++) {
            Map<String, Object> category = categories.get(i);
            header.createCell(i + 1).setCellValue(str(category.get("label")));
        }
        header.createCell(categories.size() + 1).setCellValue("合计");
        for (Cell cell : header) {
            cell.setCellStyle(styles.header);
        }

        int[] columnTotals = new int[categories.size()];
        int index = 1;
        for (Map<String, Object> theme : themes) {
            Row row = sheet.createRow(index++);
            row.createCell(0).setCellValue(str(theme.get("label")));
            Map<String, Object> cells = theme.get("cells") instanceof Map<?, ?> map
                    ? (Map<String, Object>) map : Map.of();
            for (int i = 0; i < categories.size(); i++) {
                String code = str(categories.get(i).get("category"));
                int count = intOf(cells.get(code));
                columnTotals[i] += count;
                Cell cell = row.createCell(i + 1);
                if (count == 0) {
                    cell.setCellValue("-");
                } else {
                    cell.setCellValue(count);
                }
            }
            row.createCell(categories.size() + 1).setCellValue(intOf(theme.get("total")));
        }
        Row total = sheet.createRow(index);
        total.createCell(0).setCellValue("合计");
        for (int i = 0; i < categories.size(); i++) {
            total.createCell(i + 1).setCellValue(columnTotals[i]);
        }
        total.createCell(categories.size() + 1).setCellValue(
                matrix.get("grandTotal") instanceof Number number ? number.doubleValue() : 0);
        sheet.setColumnWidth(0, 18 * 256);
        for (int i = 0; i < categories.size(); i++) {
            sheet.setColumnWidth(i + 1, 14 * 256);
        }
        sheet.setColumnWidth(categories.size() + 1, 8 * 256);
        sheet.createFreezePane(1, 1);
    }

    private static final class Styles {
        private final CellStyle header;
        private final CellStyle body;
        private final CellStyle bodyWrap;
        private final CellStyle danger;
        private final CellStyle overviewTitle;

        private Styles(XSSFWorkbook workbook) {
            XSSFColor head = new XSSFColor(new byte[] {0x1F, 0x4E, 0x5F},
                    workbook.getStylesSource().getIndexedColors());
            XSSFFont headFont = workbook.createFont();
            headFont.setColor(IndexedColors.WHITE.getIndex());
            headFont.setBold(true);
            headFont.setFontHeightInPoints((short) 10);

            XSSFCellStyle headerStyle = workbook.createCellStyle();
            headerStyle.setFillForegroundColor(head);
            headerStyle.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            headerStyle.setFont(headFont);
            headerStyle.setAlignment(HorizontalAlignment.CENTER);
            headerStyle.setVerticalAlignment(VerticalAlignment.CENTER);
            headerStyle.setWrapText(true);
            headerStyle.setBorderTop(BorderStyle.THIN);
            headerStyle.setBorderBottom(BorderStyle.THIN);
            headerStyle.setBorderLeft(BorderStyle.THIN);
            headerStyle.setBorderRight(BorderStyle.THIN);

            XSSFCellStyle bodyStyle = workbook.createCellStyle();
            bodyStyle.setVerticalAlignment(VerticalAlignment.TOP);
            bodyStyle.setBorderTop(BorderStyle.THIN);
            bodyStyle.setBorderBottom(BorderStyle.THIN);
            bodyStyle.setBorderLeft(BorderStyle.THIN);
            bodyStyle.setBorderRight(BorderStyle.THIN);

            XSSFCellStyle wrapStyle = workbook.createCellStyle();
            wrapStyle.cloneStyleFrom(bodyStyle);
            wrapStyle.setWrapText(true);

            XSSFFont red = workbook.createFont();
            red.setColor(IndexedColors.DARK_RED.getIndex());
            red.setBold(true);
            XSSFCellStyle dangerStyle = workbook.createCellStyle();
            dangerStyle.cloneStyleFrom(wrapStyle);
            dangerStyle.setFont(red);

            XSSFCellStyle title = workbook.createCellStyle();
            XSSFFont titleFont = workbook.createFont();
            titleFont.setBold(true);
            titleFont.setFontHeightInPoints((short) 12);
            title.setFont(titleFont);

            this.header = headerStyle;
            this.body = bodyStyle;
            this.bodyWrap = wrapStyle;
            this.danger = dangerStyle;
            this.overviewTitle = title;
        }

        private boolean wrap(int index) {
            for (int wrapColumn : WRAP_COLUMNS) {
                if (wrapColumn == index) {
                    return true;
                }
            }
            return false;
        }

        private final boolean[] wrap = wrapArray();

        private boolean[] wrapArray() {
            boolean[] values = new boolean[COLUMNS.length];
            for (int i = 0; i < values.length; i++) {
                values[i] = wrap(i);
            }
            return values;
        }
    }
}
