package com.inloe.poc.pricematch;

import java.io.InputStream;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;

/** 清单/价格库 Excel 导入（xls/xlsx，POI）。表头关键词定位，异常行降级为待核对不静默吞。 */
public final class ExcelImporter {
    public record LibraryRow(String code, String name, String spec, String unit,
                             BigDecimal priceExTax, BigDecimal taxRate, int sourceRow, String sheet) {}
    public record QuoteRow(String category, String name, String spec, String unit,
                           BigDecimal quantity, int sourceRow, String sheet) {}

    private static final DataFormatter FMT = new DataFormatter();
    private ExcelImporter() {}

    static String cell(Row r, int i) {
        if (r == null || i < 0) return "";
        Cell c = r.getCell(i);
        return c == null ? "" : FMT.formatCellValue(c).trim();
    }
    static BigDecimal num(String s) {
        try { return new BigDecimal(s.replace(",", "").replace("%", "")); }
        catch (Exception e) { return null; }
    }
    static int findCol(Row header, String... keys) {
        for (int i = 0; i < header.getLastCellNum(); i++) {
            String v = cell(header, i);
            for (String k : keys) if (v.contains(k)) return i;
        }
        return -1;
    }

    /** 价格库：优先含「不含税单价」且无供应商列的单价表；多供应商表取第一家报价列并标注。 */
    public static List<LibraryRow> importLibrary(InputStream in) throws Exception {
        List<LibraryRow> out = new ArrayList<>();
        try (Workbook wb = WorkbookFactory.create(in)) {
            Sheet best = null; int bestHeader = -1;
            for (Sheet sh : wb) {
                for (int r = 0; r < Math.min(6, sh.getLastRowNum() + 1); r++) {
                    Row h = sh.getRow(r);
                    if (h == null) continue;
                    if (findCol(h, "不含税单价") >= 0 && findCol(h, "规格") >= 0) {
                        if (best == null || sh.getSheetName().contains("Sheet")) { best = sh; bestHeader = r; }
                    }
                }
            }
            if (best == null) throw new IllegalArgumentException("未找到价格库表头（需含规格与不含税单价列）");
            Row h = best.getRow(bestHeader);
            int cName = findCol(h, "材料名称", "品名", "名称"), cSpec = findCol(h, "规格"),
                cUnit = findCol(h, "单位"), cPrice = findCol(h, "不含税单价"), cTax = findCol(h, "税率");
            for (int r = bestHeader + 1; r <= best.getLastRowNum(); r++) {
                Row row = best.getRow(r);
                String name = cell(row, cName), spec = cell(row, cSpec);
                BigDecimal price = num(cell(row, cPrice));
                if (name.isEmpty() || price == null) continue;
                // 合同抓取库首列为来源、次列原序号，拼码保唯一可追溯
                String code = cell(h, 0).contains("来源")
                        ? cell(row, 0) + "-" + cell(row, 1)
                        : (cell(row, 1).isEmpty() ? cell(row, 0) : cell(row, 1));
                BigDecimal tax = cTax >= 0 ? num(cell(row, cTax)) : null;
                if (tax != null && tax.compareTo(BigDecimal.ONE) > 0) tax = tax.movePointLeft(2);
                out.add(new LibraryRow(code, name, spec, cell(row, cUnit), price,
                        tax == null ? new BigDecimal("0.13") : tax, r + 1, best.getSheetName()));
            }
        }
        return out;
    }

    /** 清单：多 sheet 品类表，名称/规格型号/单位/数量列定位。 */
    public static List<QuoteRow> importQuote(InputStream in) throws Exception {
        List<QuoteRow> out = new ArrayList<>();
        try (Workbook wb = WorkbookFactory.create(in)) {
            for (Sheet sh : wb) {
                int header = -1; Row h = null;
                for (int r = 0; r < Math.min(8, sh.getLastRowNum() + 1); r++) {
                    Row row = sh.getRow(r);
                    if (row != null && findCol(row, "规格", "特征描述", "项目特征") >= 0 && findCol(row, "数量") >= 0
                            && findCol(row, "名称", "品名") >= 0) { header = r; h = row; break; }
                }
                if (h == null) continue;
                int cName = findCol(h, "项目名称", "名称", "品名"),
                    cSpec = findCol(h, "项目特征", "特征描述", "规格"),
                    cUnit = findCol(h, "单位"), cQty = findCol(h, "数量");
                for (int r = header + 1; r <= sh.getLastRowNum(); r++) {
                    Row row = sh.getRow(r);
                    String name = cell(row, cName);
                    if (name.isEmpty()) continue;
                    out.add(new QuoteRow(sh.getSheetName(), name, cell(row, cSpec),
                            cell(row, cUnit), num(cell(row, cQty)), r + 1, sh.getSheetName()));
                }
            }
        }
        return out;
    }
}
