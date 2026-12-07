package com.inloe.poc.bid.export;

import static com.inloe.poc.bid.export.BidExportSupport.cut;
import static com.inloe.poc.bid.export.BidExportSupport.intOf;
import static com.inloe.poc.bid.export.BidExportSupport.locatorLine;
import static com.inloe.poc.bid.export.BidExportSupport.str;

import com.inloe.poc.bid.BidConstants;
import com.inloe.poc.bid.BidDocumentView;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import org.apache.poi.xwpf.usermodel.ParagraphAlignment;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;

/**
 * Word 解读报告：文件概况 → 十类汇总 → 废标/资格/评分/格式/技术/复核 → 双维矩阵 → 五档口径与证据局限。
 * 结构与 zc-mcp-gateway bid/export.py 对齐；所有计数来自条款与结论表，不在排版层编数。
 */
public final class BidReportDocument {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private BidReportDocument() {
    }

    public static byte[] build(String projectName, String projectCode,
            List<BidDocumentView> documents,
            List<Map<String, Object>> clauses,
            Map<String, Integer> blockCounts,
            Map<String, Object> matrix,
            List<Map<String, Object>> summary,
            Map<String, Object> findingsSummary) {
        try (XWPFDocument doc = new XWPFDocument();
                ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            title(doc, "招标文件解读报告",
                    "项目：" + projectName + "    项目编号：" + projectCode
                            + "    生成时间：" + LocalDateTime.now().format(TIME));

            heading(doc, "一、文件与解析概况", 14);
            table(doc, List.of("文件名", "类型", "状态", "文本块", "条款数", "sha256 前 10 位"),
                    documents.stream().map(d -> List.of(
                            str(d.filename()),
                            str(d.kind()),
                            str(d.status()),
                            blockCounts.getOrDefault(d.documentId(), 0),
                            countClauses(clauses, d.documentId()),
                            cut(str(d.contentHash()), 10))).toList());
            int assist = (int) clauses.stream().filter(c -> "llm_assist".equals(c.get("method"))).count();
            int manual = (int) clauses.stream().filter(c -> "manual".equals(c.get("method"))).count();
            paragraph(doc, "说明：条款由规则引擎按文本锚点归口，每条可回指原文块定位与指纹；"
                    + "扫描件与图片内证书不在覆盖范围（本系统不含 OCR）。本项目共 " + assist
                    + " 条由模型消歧兜底（标为待人工复核）、" + manual
                    + " 条已人工改判；模型只在规则未命中时补判类别，不新增原文之外的条款。");

            heading(doc, "二、十类要求汇总", 14);
            List<List<?>> summaryRows = new java.util.ArrayList<>();
            if (summary != null) {
                for (Map<String, Object> item : summary) {
                    summaryRows.add(List.of(str(item.get("label")), str(item.get("category")),
                            intOf(item.get("count"))));
                }
            }
            table(doc, List.of("类别", "口径", "条数"), summaryRows);

            clauseSection(doc, clauses, "disqualify", "三、废标红线",
                    "以下每条都是不可让渡项：任一条不满足即可能被否决投标，编制完成后须逐条签字确认。");
            clauseSection(doc, clauses, "qualification", "四、资格性条件",
                    "准入材料按主题归集，缺一项即无法通过资格审查。");
            clauseSection(doc, clauses, "scoring", "五、评分项与分值", null);
            clauseSection(doc, clauses, "format", "六、格式与编制要求", null);
            clauseSection(doc, clauses, "technical", "七、技术要求", null);
            clauseSection(doc, clauses, "manual_review", "八、待人工复核事项",
                    "招标方留空、口径并存或保留解释权的条目，不得由系统猜结论，须向招标人书面澄清。");

            heading(doc, "九、双维索引矩阵", 14);
            if (matrix != null && matrix.get("themes") instanceof List<?> themes && !themes.isEmpty()) {
                matrixTable(doc, matrix);
            } else {
                paragraph(doc, "尚未执行主题索引，主题维为空。");
            }

            heading(doc, "十、结论口径与证据局限", 14);
            paragraph(doc, "审查结论固定五档，缺证明材料一律落「证据不足待确认」，禁止自动判满足：");
            table(doc, List.of("档位", "含义"),
                    BidConstants.VERDICTS.stream().map(v -> List.of(v, BidConstants.VERDICT_LABELS.get(v))).toList());
            if (findingsSummary != null && intOf(findingsSummary.get("total")) > 0) {
                paragraph(doc, "本项目已登记结论 " + intOf(findingsSummary.get("total"))
                        + " 条（计入统计 " + intOf(findingsSummary.get("scoredTotal"))
                        + " 条，不适用 " + intOf(findingsSummary.get("excludedNotApplicable"))
                        + " 条不计入）；待人工复核 " + intOf(findingsSummary.get("pendingReview")) + " 条。");
            }
            paragraph(doc, "证据局限：文本层抽取不含图片与扫描件内容；页码锚点来自文件目录条目，"
                    + "与打印页可能存在偏差；条款正文可能截断，完整内容按「原文块定位 + 指纹」回查。");

            doc.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("生成解读报告失败", e);
        }
    }

    private static void title(XWPFDocument doc, String text, String subtitle) {
        XWPFParagraph p = doc.createParagraph();
        p.setAlignment(ParagraphAlignment.CENTER);
        XWPFRun run = p.createRun();
        run.setText(text);
        run.setBold(true);
        run.setFontSize(20);
        run.setFontFamily("宋体");
        XWPFParagraph sub = doc.createParagraph();
        sub.setAlignment(ParagraphAlignment.CENTER);
        XWPFRun subRun = sub.createRun();
        subRun.setText(subtitle);
        subRun.setFontSize(10);
        subRun.setFontFamily("宋体");
    }

    private static void heading(XWPFDocument doc, String text, int size) {
        XWPFParagraph p = doc.createParagraph();
        p.setSpacingBefore(200);
        p.setSpacingAfter(80);
        XWPFRun run = p.createRun();
        run.setText(text);
        run.setBold(true);
        run.setFontSize(size);
        run.setFontFamily("宋体");
    }

    private static void paragraph(XWPFDocument doc, String text) {
        XWPFParagraph p = doc.createParagraph();
        XWPFRun run = p.createRun();
        run.setText(text);
        run.setFontSize(10);
        run.setFontFamily("宋体");
    }

    private static void clauseSection(XWPFDocument doc, List<Map<String, Object>> clauses,
            String category, String title, String note) {
        List<Map<String, Object>> items = clauses.stream()
                .filter(c -> category.equals(c.get("category")))
                .toList();
        heading(doc, title + "（" + items.size() + " 条）", 14);
        if (note != null) {
            paragraph(doc, note);
        }
        if (items.isEmpty()) {
            paragraph(doc, "本文件未识别到该类要求；如与实际情况不符，请用条款改判后重新导出。");
            return;
        }
        table(doc, List.of("条款号", "要求", "编列内容/规格", "责任岗位", "依据定位"),
                items.stream().map(c -> {
                    String theme = str(c.get("theme"));
                    if (theme.isEmpty()) {
                        theme = "unclassified";
                    }
                    return List.of(
                            str(c.get("code")).isEmpty() ? "-" : str(c.get("code")),
                            cut(str(c.get("title")), 120),
                            cut(str(c.get("body")), 200),
                            BidExportSupport.role(theme),
                            locatorLine(c));
                }).toList());
    }

    @SuppressWarnings("unchecked")
    private static void matrixTable(XWPFDocument doc, Map<String, Object> matrix) {
        List<Map<String, Object>> categories = (List<Map<String, Object>>) matrix.get("categories");
        List<Map<String, Object>> themes = (List<Map<String, Object>>) matrix.get("themes");
        XWPFTable table = doc.createTable(1, categories.size() + 2);
        table.setStyleID("Table Grid");
        XWPFTableRow header = table.getRow(0);
        setCell(header.getCell(0), "主题", true);
        for (int i = 0; i < categories.size(); i++) {
            setCell(header.getCell(i + 1), str(categories.get(i).get("label")), true);
        }
        setCell(header.getCell(categories.size() + 1), "合计", true);
        for (Map<String, Object> theme : themes) {
            XWPFTableRow row = table.createRow();
            setCell(row.getCell(0), str(theme.get("label")), false);
            Map<String, Object> cells = theme.get("cells") instanceof Map<?, ?> map
                    ? (Map<String, Object>) map : Map.of();
            for (int i = 0; i < categories.size(); i++) {
                String code = str(categories.get(i).get("category"));
                int count = intOf(cells.get(code));
                setCell(row.getCell(i + 1), count == 0 ? "-" : String.valueOf(count), false);
            }
            setCell(row.getCell(categories.size() + 1), str(intOf(theme.get("total"))), false);
        }
    }

    private static void table(XWPFDocument doc, List<String> headers, List<? extends List<?>> rows) {
        XWPFTable table = doc.createTable(1 + rows.size(), headers.size());
        table.setStyleID("Table Grid");
        XWPFTableRow header = table.getRow(0);
        for (int i = 0; i < headers.size(); i++) {
            setCell(header.getCell(i), headers.get(i), true);
        }
        for (int r = 0; r < rows.size(); r++) {
            XWPFTableRow row = table.getRow(r + 1);
            List<?> values = rows.get(r);
            for (int i = 0; i < headers.size(); i++) {
                Object value = i < values.size() ? values.get(i) : "";
                setCell(row.getCell(i), str(value), false);
            }
        }
        doc.createParagraph();
    }

    private static void setCell(XWPFTableCell cell, String text, boolean bold) {
        cell.setText(text == null ? "" : text);
        for (XWPFParagraph p : cell.getParagraphs()) {
            for (XWPFRun run : p.getRuns()) {
                run.setFontFamily("宋体");
                run.setFontSize(9);
                run.setBold(bold);
            }
        }
    }

    private static int countClauses(List<Map<String, Object>> clauses, String documentId) {
        return (int) clauses.stream().filter(c -> documentId.equals(c.get("documentId"))).count();
    }
}
