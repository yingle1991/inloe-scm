package com.inloe.poc.pricematch;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;

/**
 * 合同/集采表抽取（入库中心 P1）。Excel/DOCX 表格按表头定位；
 * PDF 有文本层按行启发式抽取，扫描件无文本层标 OCR_PENDING 强制人工预览录入，
 * 不假装已 OCR。金额勾稽不过标异常不入库。模型不参与定价。
 */
public final class ContractExtractor {
    public record ExtractRow(int rowNo, String name, String spec, String brand, String unit,
                             BigDecimal quantity, BigDecimal priceExTax, BigDecimal taxRate,
                             BigDecimal amount, String supplier, String anomaly, String rawText) {}
    public record DetectedDate(java.time.LocalDate date, String source) {}
    public record ExtractResult(List<ExtractRow> rows, boolean scannedPdf, int pageCount,
                                DetectedDate contractDate) {
        public ExtractResult(List<ExtractRow> rows, boolean scannedPdf, int pageCount) {
            this(rows, scannedPdf, pageCount, null);
        }
    }

    private ContractExtractor() {}

    public static ExtractResult extract(String fileName, byte[] bytes) throws Exception {
        String fn = fileName == null ? "" : fileName.toLowerCase();
        if (fn.endsWith(".pdf")) return extractPdf(bytes);
        if (fn.endsWith(".docx")) return extractDocxResult(bytes);
        return extractExcelResult(bytes);
    }

    /** 金额勾稽：数量×单价（不含税或含税任一口径）与金额偏差≤1%或≤1元通过。 */
    public static String amountCheck(BigDecimal qty, BigDecimal price, BigDecimal tax, BigDecimal amount) {
        if (qty == null || amount == null) return null; // 缺数量/金额无法勾稽，靠人工预览
        if (price == null) return "单价缺失";
        BigDecimal ex = qty.multiply(price);
        BigDecimal incl = ex.multiply(BigDecimal.ONE.add(tax == null ? new BigDecimal("0.13") : tax));
        if (close(ex, amount) || close(incl, amount)) return null;
        return "金额勾稽不过：数量×单价=" + ex.setScale(2, RoundingMode.HALF_UP)
                + "（含税" + incl.setScale(2, RoundingMode.HALF_UP) + "）≠金额" + amount;
    }
    static boolean close(BigDecimal a, BigDecimal b) {
        BigDecimal diff = a.subtract(b).abs();
        return diff.compareTo(BigDecimal.ONE) <= 0
                || (b.signum() != 0 && diff.divide(b.abs(), 4, RoundingMode.HALF_UP)
                        .compareTo(new BigDecimal("0.01")) <= 0);
    }

    static ExtractResult extractExcelResult(byte[] bytes) throws Exception {
        StringBuilder text = new StringBuilder();
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(bytes))) {
            for (Sheet sh : wb) for (Row row : sh) {
                for (int i = 0; i < row.getLastCellNum(); i++)
                    text.append(ExcelImporter.cell(row, i)).append(' ');
                text.append('\n');
                if (text.length() > 200_000) break;
            }
        }
        return new ExtractResult(extractExcel(bytes), false, 0, detectContractDate(text.toString()));
    }

    static List<ExtractRow> extractExcel(byte[] bytes) throws Exception {
        List<ExtractRow> out = new ArrayList<>();
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(bytes))) {
            for (Sheet sh : wb) {
                int header = -1; Row h = null;
                for (int r = 0; r < Math.min(10, sh.getLastRowNum() + 1); r++) {
                    Row row = sh.getRow(r);
                    if (row != null && ExcelImporter.findCol(row, "单价") >= 0
                            && ExcelImporter.findCol(row, "品名", "物料", "物资", "名称", "材料", "项目") >= 0) {
                        header = r; h = row; break;
                    }
                }
                if (h == null) continue;
                int cName = ExcelImporter.findCol(h, "材料名称", "物料名称", "品名", "物料", "物资", "名称", "项目名称"),
                    cSpec = ExcelImporter.findCol(h, "规格", "型号", "特征"),
                    cBrand = ExcelImporter.findCol(h, "品牌", "商标"),
                    cUnit = ExcelImporter.findCol(h, "单位"),
                    cQty = ExcelImporter.findCol(h, "数量"),
                    cPrice = ExcelImporter.findCol(h, "税前单价", "不含税单价", "综合单价", "单价"),
                    cAmount = ExcelImporter.findCol(h, "金额", "合价", "总价"),
                    cTax = ExcelImporter.findCol(h, "税率"),
                    cSupplier = ExcelImporter.findCol(h, "供应商", "厂家", "供货");
                for (int r = header + 1; r <= sh.getLastRowNum(); r++) {
                    Row row = sh.getRow(r);
                    String name = ExcelImporter.cell(row, cName);
                    BigDecimal price = ExcelImporter.num(ExcelImporter.cell(row, cPrice));
                    if (name.isEmpty() || name.contains("合计") || name.contains("总计")) continue;
                    BigDecimal qty = cQty >= 0 ? ExcelImporter.num(ExcelImporter.cell(row, cQty)) : null;
                    BigDecimal amount = cAmount >= 0 ? ExcelImporter.num(ExcelImporter.cell(row, cAmount)) : null;
                    BigDecimal tax = cTax >= 0 ? ExcelImporter.num(ExcelImporter.cell(row, cTax)) : null;
                    if (tax != null && tax.compareTo(BigDecimal.ONE) > 0) tax = tax.movePointLeft(2);
                    if (tax == null) tax = new BigDecimal("0.13");
                    String anomaly = price == null ? "单价缺失或非数字"
                            : amountCheck(qty, price, tax, amount);
                    out.add(new ExtractRow(r + 1, name, ExcelImporter.cell(row, cSpec),
                            cBrand >= 0 ? ExcelImporter.cell(row, cBrand) : "",
                            ExcelImporter.cell(row, cUnit), qty, price, tax, amount,
                            cSupplier >= 0 ? ExcelImporter.cell(row, cSupplier) : "",
                            anomaly, sh.getSheetName()));
                }
            }
        }
        if (out.isEmpty()) out.add(new ExtractRow(0, "", "", "", "", null, null,
                new BigDecimal("0.13"), null, "",
                "未识别到价格行：前10行未找到含物料/品名列与单价列的表头，或人工预览补录", "excel-diagnostic"));
        return out;
    }

    static ExtractResult extractDocxResult(byte[] bytes) throws Exception {
        StringBuilder text = new StringBuilder();
        try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(bytes))) {
            doc.getParagraphs().forEach(pg -> text.append(pg.getText()).append('\n'));
            doc.getTables().forEach(t -> t.getRows().forEach(r ->
                    r.getTableCells().forEach(c -> text.append(c.getText()).append(' '))));
        }
        return new ExtractResult(extractDocx(bytes), false, 0, detectContractDate(text.toString()));
    }

    static List<ExtractRow> extractDocx(byte[] bytes) throws Exception {
        List<ExtractRow> out = new ArrayList<>();
        List<String> diag = new ArrayList<>();
        try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(bytes))) {
            List<XWPFTable> tables = new ArrayList<>(doc.getTables());
            // 嵌套表（合同附件常见）一并扫描
            for (XWPFTable t : new ArrayList<>(tables))
                t.getRows().forEach(r -> r.getTableCells().forEach(c -> tables.addAll(c.getTables())));
            diag.add("共" + tables.size() + "张表");
            for (XWPFTable table : tables) {
                List<XWPFTableRow> rows = table.getRows();
                if (rows.size() < 2) continue;
                // 表头不一定在首行（标题/合并行在前），前5行内扫描；同义词覆盖合同模板
                int header = -1; List<String> head = null;
                int cName=-1,cSpec=-1,cBrand=-1,cUnit=-1,cQty=-1,cPrice=-1,cAmount=-1,cTax=-1;
                for (int hr = 0; hr < Math.min(5, rows.size()); hr++) {
                    List<String> h = cells(rows.get(hr));
                    int n = col(h, "物料名称","物资名称","材料名称","项目名称","品名","物料","物资","产品","名称","材料","项目");
                    int pr = col(h, "税前单价","不含税单价","综合单价","单价","价格");
                    if (n >= 0 && pr >= 0 && n != pr) {
                        header = hr; head = h; cName = n; cPrice = pr;
                        cSpec = col(h, "规格型号","规格","型号","特征");
                        cBrand = col(h, "品牌","商标","厂家");
                        cUnit = col(h, "单位"); cQty = col(h, "数量","工程量");
                        cAmount = col(h, "含税合价","合价","金额","总价","小计");
                        cTax = col(h, "税率");
                        break;
                    }
                }
                if (header < 0) {
                    List<String> h0 = cells(rows.get(0));
                    diag.add(rows.size() + "行表表头未匹配[" + String.join("/", h0.subList(0, Math.min(6, h0.size()))) + "]");
                    continue;
                }
                for (int r = header + 1; r < rows.size(); r++) {
                    List<String> cs = cells(rows.get(r));
                    String name = get(cs, cName);
                    if (name.isEmpty() || name.contains("合计") || name.contains("总计")) continue;
                    BigDecimal price = ExcelImporter.num(get(cs, cPrice));
                    BigDecimal qty = cQty >= 0 ? ExcelImporter.num(get(cs, cQty)) : null;
                    BigDecimal amount = cAmount >= 0 ? ExcelImporter.num(get(cs, cAmount)) : null;
                    BigDecimal tax = cTax >= 0 ? ExcelImporter.num(get(cs, cTax)) : null;
                    if (tax != null && tax.compareTo(BigDecimal.ONE) > 0) tax = tax.movePointLeft(2);
                    if (tax == null) tax = new BigDecimal("0.13");
                    String anomaly = price == null ? "单价缺失或非数字" : amountCheck(qty, price, tax, amount);
                    out.add(new ExtractRow(r + 1, name, get(cs, cSpec), get(cs, cBrand),
                            get(cs, cUnit), qty, price, tax, amount, "", anomaly, "docx-table"));
                }
            }
        }
        if (out.isEmpty()) {
            // 不静默0行：明示失败原因进差异预览异常行，管理员可见可补录
            out.add(new ExtractRow(0, "", "", "", "", null, null, new BigDecimal("0.13"), null, "",
                    "未识别到价格行：" + String.join("；", diag)
                    + "。需含物料/品名列与单价列的表格，或人工预览补录", "docx-diagnostic"));
        }
        return out;
    }
    static List<String> cells(XWPFTableRow row) {
        List<String> out = new ArrayList<>();
        row.getTableCells().forEach(c -> out.add(c.getText() == null ? "" : c.getText().trim()));
        return out;
    }
    static int col(List<String> head, String... keys) {
        for (int i = 0; i < head.size(); i++)
            for (String k : keys) if (head.get(i).contains(k)) return i;
        return -1;
    }
    static String get(List<String> cs, int i) { return i < 0 || i >= cs.size() ? "" : cs.get(i); }

    // PDF 文本行尾部数字串。合同附件常见五段尾：数量 税前单价 税率% 含税单价 含税合价
    // （如附件1材料价格明细表）；旧三段尾：数量 单位 单价 金额。税率%段旧正则匹配不到，
    // 整表静默0行——Boss 2026-12-31 实测洁具阀门合同47行全漏，根源在此。
    private static final Pattern TAX_TAIL = Pattern.compile(
            "(\\d+(?:\\.\\d+)?)\\s+(\\d+(?:\\.\\d+)?)\\s+(\\d+(?:\\.\\d+)?)\\s*%\\s+"
            + "(\\d+(?:\\.\\d+)?)\\s+(\\d+(?:\\.\\d+)?)\\s*$");
    private static final Pattern TAIL = Pattern.compile(
            "(\\d+(?:\\.\\d+)?)\\s*(米|套|个|台|只|盏|箱|卷|kg|KG|吨|m|M)?\\s+(\\d+(?:\\.\\d+)?)\\s+(\\d+(?:\\.\\d+)?)\\s*$");
    private static final java.util.Set<String> UNITS = java.util.Set.of(
            "个","套","根","台","只","盏","箱","卷","米","吨","kg","KG","m","M","件","组","副","块","片","条","支","把","平方米","立方米");

    static ExtractResult extractPdf(byte[] bytes) throws Exception {
        try (PDDocument doc = Loader.loadPDF(bytes)) {
            int pages = doc.getNumberOfPages();
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            String text = stripper.getText(doc);
            long nonSpace = text.chars().filter(c -> !Character.isWhitespace(c)).count();
            if (pages == 0 || nonSpace < 50L * pages) {
                // 扫描件：无文本层，明示待 OCR/人工预览，不编造行
                return new ExtractResult(List.of(new ExtractRow(0, "", "", "", "", null, null,
                        new BigDecimal("0.13"), null, "",
                        "扫描件无文本层（" + pages + "页），待OCR/人工预览录入", "")), true, pages);
            }
            List<ExtractRow> out = new ArrayList<>();
            int sinceRow = 99;
            String[] lines = text.split("\\R");
            for (int i = 0; i < lines.length; i++) {
                String line = lines[i].trim().replaceAll("\\s+", " ");
                if (line.isEmpty()) continue;
                sinceRow++;
                Matcher tm = TAX_TAIL.matcher(line);
                Matcher m = tm.find() ? null : TAIL.matcher(line);
                boolean taxTail = tm.reset().find();
                if (!taxTail && !m.find()) {
                    // 规格续行（如「2.材质:铸钢」）：并入上一行规格，不丢属性信息
                    if (!out.isEmpty() && sinceRow <= 6 && isSpecContinuation(line)) {
                        ExtractRow last = out.remove(out.size() - 1);
                        String spec = (last.spec() + " " + line).trim();
                        out.add(new ExtractRow(last.rowNo(), last.name(), spec, last.brand(),
                                last.unit(), last.quantity(), last.priceExTax(), last.taxRate(),
                                last.amount(), last.supplier(), last.anomaly(), last.rawText()));
                    }
                    continue;
                }
                Matcher hit = taxTail ? tm : m;
                String head = line.substring(0, hit.start()).trim();
                if (head.length() < 2 || head.contains("合计") || head.contains("总计")) continue;
                BigDecimal qty, price, tax, amount;
                if (taxTail) {
                    qty = new BigDecimal(tm.group(1));
                    price = new BigDecimal(tm.group(2));
                    tax = new BigDecimal(tm.group(3)).movePointLeft(2);
                    amount = new BigDecimal(tm.group(5)); // 含税合价，勾稽走含税口径
                } else {
                    qty = new BigDecimal(m.group(1));
                    price = new BigDecimal(m.group(3));
                    tax = new BigDecimal("0.13");
                    amount = new BigDecimal(m.group(4));
                }
                String[] parsed = parsePdfHead(head); // name/spec/brand/unit
                if (parsed[0].isBlank()) continue;
                String anomaly = amountCheck(qty, price, tax, amount);
                out.add(new ExtractRow(i + 1, parsed[0], parsed[1], parsed[2], parsed[3],
                        qty, price, tax, amount, "",
                        anomaly == null ? "PDF文本抽取，发布前人工核对品名规格" : anomaly, line));
                sinceRow = 0;
            }
            if (out.isEmpty()) {
                // 不静默0行：明示诊断进差异预览异常行（同 docx/excel 口径）
                out.add(new ExtractRow(0, "", "", "", "", null, null, new BigDecimal("0.13"),
                        null, "", "未识别到价格行：PDF共" + pages + "页有文本层，但未匹配到"
                        + "「数量 税前单价 税率% 含税单价 合价」或「数量 单价 金额」表尾，"
                        + "请人工预览补录或转扫描OCR", "pdf-diagnostic"));
            }
            return new ExtractResult(out, false, pages, detectContractDate(text));
        }
    }

    /** 规格续行判定：编号小节/材质连接等属性行，且不是表头页脚。 */
    static boolean isSpecContinuation(String line) {
        if (line.contains("税 前 单 价") || line.contains("税前单价") || line.startsWith("附件")
                || line.matches("-\\s*\\d+\\s*-") || line.contains("材料价格明细表") || line.startsWith("备注") || line.startsWith("投标单价")
                || line.equals("合") || line.equals("计") || line.contains("合计")) return false;
        return line.matches("^[\\d]+[.、].*") || line.startsWith("材质") || line.startsWith("阀体")
                || line.startsWith("阀盘") || line.startsWith("连接") || line.startsWith("规格")
                || line.startsWith("配套") || line.length() <= 4;
    }

    /** 解析表尾前文本：[序号] 品名 规格… 单位 [品牌]。品名取首词，余为规格。 */
    static String[] parsePdfHead(String head) {
        String h = head.replaceFirst("^\\d+\\s+", "").trim();
        String[] toks = h.split("\\s+");
        String unit = "", brand = "";
        int end = toks.length;
        if (end >= 2 && UNITS.contains(toks[end - 2]) && !UNITS.contains(toks[end - 1])) {
            unit = toks[end - 2]; brand = toks[end - 1]; end -= 2;
        } else if (end >= 1 && UNITS.contains(toks[end - 1])) {
            unit = toks[end - 1]; end -= 1;
        }
        if (end <= 0) return new String[]{"", "", brand, unit};
        String name = toks[0];
        String spec = end > 1 ? String.join(" ", java.util.Arrays.copyOfRange(toks, 1, end)) : "";
        return new String[]{name, spec, brand, unit};
    }

    // ---------- 合同日期自动识别（Boss追问）：生效>签订/签署>合同期限起始；交货/付款等不误认 ----------
    private static final String DATE_RE =
            "(\\d{4})\\s*[年\\-/\\.]\\s*(\\d{1,2})\\s*[月\\-/\\.]\\s*(\\d{1,2})\\s*日?";
    private static final String[][] DATE_KEYWORDS = {
            {"生效日期", "生效日", "合同生效", "生效时间"},
            {"签订日期", "签署日期", "签约日期", "签订时间", "签署时间", "合同日期",
             "签订于", "签署于", "签约于", "订立于"},
            {"合同期限", "合同有效期", "有效期自", "履行期限", "合作期限"}};

    /** 从合同全文识别签订/生效日期，返回日期+来源片段；识别不到返回 null，不编造。 */
    public static DetectedDate detectContractDate(String text) {
        if (text == null || text.isBlank()) return null;
        String t = text.replaceAll("[ \\t\\u3000]+", " ");
        for (String[] group : DATE_KEYWORDS) {
            for (String kw : group) {
                // 关键词后 40 字内找日期（容忍冒号/自/于/：2026年..）
                Matcher m = Pattern.compile(Pattern.quote(kw) + "[^\\d]{0,12}?" + DATE_RE)
                        .matcher(t);
                while (m.find()) {
                    DetectedDate d = toDate(m, kw);
                    if (d != null) return d;
                }
                // 「自2026年1月1日起生效」式：日期在关键词前
                if (kw.contains("生效")) {
                    Matcher m2 = Pattern.compile(DATE_RE + "\\s*(起|开始)?\\s*生效").matcher(t);
                    while (m2.find()) {
                        DetectedDate d = toDate(m2, "生效");
                        if (d != null) return d;
                    }
                }
            }
        }
        return null;
    }
    private static DetectedDate toDate(Matcher m, String kw) {
        try {
            int y = Integer.parseInt(m.group(1)), mo = Integer.parseInt(m.group(2)),
                d = Integer.parseInt(m.group(3));
            if (y < 2000 || y > 2100) return null;
            java.time.LocalDate date = java.time.LocalDate.of(y, mo, d);
            String snippet = m.group().replaceAll("\\s+", "");
            return new DetectedDate(date, "自动识别「" + kw + "」：" + snippet);
        } catch (Exception e) { return null; }
    }
}
