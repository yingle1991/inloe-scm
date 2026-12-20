package com.inloe.poc.bid.writing;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import org.apache.poi.xwpf.usermodel.ParagraphAlignment;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;

/** 标书合并导出 Word：按章节顺序渲染 Markdown 标题、段落、列表与表格。 */
public final class BidWritingDocx {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private BidWritingDocx() {
    }

    public record ChapterDoc(String title, String content) {
    }

    public static byte[] build(String title, String subject, String projectName, List<ChapterDoc> chapters) {
        try (XWPFDocument doc = new XWPFDocument();
                ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            XWPFParagraph cover = doc.createParagraph();
            cover.setAlignment(ParagraphAlignment.CENTER);
            XWPFRun coverRun = cover.createRun();
            coverRun.setText(title == null || title.isBlank() ? "投标文件" : title);
            coverRun.setBold(true);
            coverRun.setFontSize(22);
            coverRun.setFontFamily("宋体");

            XWPFParagraph sub = doc.createParagraph();
            sub.setAlignment(ParagraphAlignment.CENTER);
            XWPFRun subRun = sub.createRun();
            subRun.setText("投标人：" + nz(subject) + "    项目：" + nz(projectName)
                    + "    生成时间：" + LocalDateTime.now().format(TIME));
            subRun.setFontSize(10);
            subRun.setFontFamily("宋体");

            for (ChapterDoc chapter : chapters) {
                renderContent(doc, chapter.content());
            }
            doc.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("生成投标文件 Word 失败", e);
        }
    }

    private static void renderContent(XWPFDocument doc, String content) {
        String[] lines = (content == null ? "" : content).replace("\r\n", "\n").split("\n", -1);
        int i = 0;
        while (i < lines.length) {
            String raw = lines[i];
            String line = raw.strip();
            if (line.isEmpty()) {
                i++;
                continue;
            }
            if (line.startsWith("```")) {
                i++;
                while (i < lines.length && !lines[i].strip().startsWith("```")) {
                    String codeLine = lines[i].stripTrailing();
                    if (!codeLine.isBlank()) {
                        paragraph(doc, codeLine, 9, false);
                    }
                    i++;
                }
                i++;
                continue;
            }
            if (line.startsWith("|") && i + 1 < lines.length && isTableSeparator(lines[i + 1])) {
                List<List<String>> rows = new ArrayList<>();
                rows.add(splitRow(line));
                i += 2;
                while (i < lines.length && lines[i].strip().startsWith("|")) {
                    rows.add(splitRow(lines[i].strip()));
                    i++;
                }
                table(doc, rows);
                continue;
            }
            int hashes = 0;
            while (hashes < line.length() && hashes < 4 && line.charAt(hashes) == '#') {
                hashes++;
            }
            if (hashes > 0 && hashes < line.length() && line.charAt(hashes) == ' ') {
                int size = switch (hashes) {
                    case 1 -> 16;
                    case 2 -> 14;
                    case 3 -> 12;
                    default -> 11;
                };
                heading(doc, stripInline(line.substring(hashes + 1).strip()), size);
                i++;
                continue;
            }
            if (line.startsWith("- ") || line.startsWith("* ") || line.matches("^\\d+[.、]\\s+.*")) {
                paragraph(doc, "• " + stripInline(line.replaceFirst("^(?:[-*]|\\d+[.、])\\s+", "")), 10, false);
                i++;
                continue;
            }
            StringBuilder para = new StringBuilder(stripInline(line));
            i++;
            while (i < lines.length) {
                String next = lines[i].strip();
                if (next.isEmpty() || next.startsWith("#") || next.startsWith("```") || next.startsWith("|")
                        || next.startsWith("- ") || next.startsWith("* ") || next.matches("^\\d+[.、]\\s+.*")) {
                    break;
                }
                para.append(next);
                i++;
            }
            paragraph(doc, para.toString(), 10, false);
        }
    }

    private static boolean isTableSeparator(String line) {
        String t = line.strip();
        return t.startsWith("|") && t.contains("-") && t.matches("^[|\\s:\\-]+$");
    }

    private static List<String> splitRow(String line) {
        String t = line.strip();
        if (t.startsWith("|")) {
            t = t.substring(1);
        }
        if (t.endsWith("|")) {
            t = t.substring(0, t.length() - 1);
        }
        List<String> cells = new ArrayList<>();
        for (String cell : t.split("\\|", -1)) {
            cells.add(stripInline(cell.strip()));
        }
        return cells;
    }

    private static void table(XWPFDocument doc, List<List<String>> rows) {
        if (rows.isEmpty()) {
            return;
        }
        int cols = rows.stream().mapToInt(List::size).max().orElse(1);
        XWPFTable table = doc.createTable(rows.size(), Math.max(1, cols));
        table.setStyleID("Table Grid");
        for (int r = 0; r < rows.size(); r++) {
            XWPFTableRow row = table.getRow(r);
            List<String> values = rows.get(r);
            for (int c = 0; c < cols; c++) {
                setCell(row.getCell(c), c < values.size() ? values.get(c) : "", r == 0);
            }
        }
        doc.createParagraph();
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

    private static void paragraph(XWPFDocument doc, String text, int size, boolean bold) {
        XWPFParagraph p = doc.createParagraph();
        XWPFRun run = p.createRun();
        run.setText(text);
        run.setFontSize(size);
        run.setBold(bold);
        run.setFontFamily("宋体");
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

    private static String stripInline(String text) {
        return text == null ? "" : text.replace("**", "").replace("__", "").replace("`", "");
    }

    private static String nz(String value) {
        return value == null ? "" : value;
    }
}
