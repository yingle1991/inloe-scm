package com.inloe.poc.web;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 人资工作台只读结果的安全 Markdown 渲染：先整体 HTML 转义，再生成受限标签；不信任原始 HTML。
 * 仅支持标题、引用、列表、粗体、行内代码、分隔线与表格；候选表（含 EMPLID 列）附带人才画像跳转表单。
 */
final class HrMarkdownRenderer {

    private static final Pattern BOLD = Pattern.compile("\\*\\*(.+?)\\*\\*");
    private static final Pattern CODE = Pattern.compile("`([^`]+)`");
    private static final Pattern ORDERED = Pattern.compile("^\\d+[.)]\\s+.*");
    private static final Pattern SEPARATOR_CELL = Pattern.compile("^:?-{3,}:?$");

    private HrMarkdownRenderer() {
    }

    static String render(String markdown, String csrfParam, String csrfToken, boolean profileAction) {
        String normalized = markdown == null ? "" : markdown.replace("\r\n", "\n").replace('\r', '\n');
        String[] lines = normalized.split("\n", -1);
        StringBuilder out = new StringBuilder();
        int i = 0;
        while (i < lines.length) {
            String line = lines[i].trim();
            if (line.isEmpty()) {
                i++;
                continue;
            }
            int heading = headingLevel(line);
            if (heading > 0) {
                int tag = Math.min(heading + 1, 5);
                out.append("<h").append(tag).append(" class=\"hr-md-h").append(heading).append("\">")
                        .append(inline(line.substring(heading).trim()))
                        .append("</h").append(tag).append(">");
                i++;
                continue;
            }
            if (line.startsWith(">")) {
                out.append("<blockquote class=\"hr-quote\">")
                        .append(inline(line.substring(1).trim()))
                        .append("</blockquote>");
                i++;
                continue;
            }
            if (line.equals("---") || line.equals("***")) {
                out.append("<hr>");
                i++;
                continue;
            }
            if (line.startsWith("|") && i + 1 < lines.length && isSeparator(lines[i + 1])) {
                i = renderTable(lines, i, out, csrfParam, csrfToken, profileAction);
                continue;
            }
            if (line.startsWith("- ") || line.startsWith("* ")) {
                out.append("<ul class=\"hr-list\">");
                while (i < lines.length) {
                    String item = lines[i].trim();
                    if (!(item.startsWith("- ") || item.startsWith("* "))) {
                        break;
                    }
                    out.append("<li>").append(inline(item.substring(2).trim())).append("</li>");
                    i++;
                }
                out.append("</ul>");
                continue;
            }
            if (ORDERED.matcher(line).matches()) {
                out.append("<ol class=\"hr-list\">");
                while (i < lines.length) {
                    String item = lines[i].trim();
                    if (!ORDERED.matcher(item).matches()) {
                        break;
                    }
                    out.append("<li>").append(inline(item.replaceFirst("^\\d+[.)]\\s+", "").trim())).append("</li>");
                    i++;
                }
                out.append("</ol>");
                continue;
            }
            out.append("<p>").append(inline(line)).append("</p>");
            i++;
        }
        return out.toString();
    }

    private static int headingLevel(String line) {
        int level = 0;
        while (level < line.length() && level < 4 && line.charAt(level) == '#') {
            level++;
        }
        if (level == 0 || level >= line.length()) {
            return 0;
        }
        char next = line.charAt(level);
        return next == ' ' || next == '\t' ? level : 0;
    }

    private static boolean isSeparator(String raw) {
        String line = raw.trim();
        if (!line.startsWith("|") || !line.contains("-")) {
            return false;
        }
        List<String> cells = cells(line);
        if (cells.size() < 2) {
            return false;
        }
        for (String cell : cells) {
            if (!SEPARATOR_CELL.matcher(cell).matches()) {
                return false;
            }
        }
        return true;
    }

    private static List<String> cells(String raw) {
        String line = raw.trim();
        if (line.startsWith("|")) {
            line = line.substring(1);
        }
        if (line.endsWith("|")) {
            line = line.substring(0, line.length() - 1);
        }
        String[] parts = line.split("\\|", -1);
        List<String> list = new ArrayList<>(parts.length);
        for (String part : parts) {
            list.add(part.trim());
        }
        return list;
    }

    private static int renderTable(String[] lines, int start, StringBuilder out,
            String csrfParam, String csrfToken, boolean profileAction) {
        List<String> header = cells(lines[start]);
        int emplidCol = -1;
        for (int c = 0; c < header.size(); c++) {
            if ("EMPLID".equalsIgnoreCase(header.get(c))) {
                emplidCol = c;
                break;
            }
        }
        boolean actionable = profileAction && emplidCol >= 0
                && csrfParam != null && !csrfParam.isBlank()
                && csrfToken != null && !csrfToken.isBlank();
        out.append("<div class=\"hr-table-wrap\"><table class=\"hr-md-table\"><thead><tr>");
        for (String cell : header) {
            out.append("<th>").append(inline(cell)).append("</th>");
        }
        if (actionable) {
            out.append("<th>下一步</th>");
        }
        out.append("</tr></thead><tbody>");
        int i = start + 2;
        while (i < lines.length) {
            String line = lines[i].trim();
            if (line.isEmpty() || !line.startsWith("|")) {
                break;
            }
            List<String> row = cells(line);
            out.append("<tr>");
            for (int c = 0; c < header.size(); c++) {
                out.append("<td>").append(inline(c < row.size() ? row.get(c) : "")).append("</td>");
            }
            if (actionable) {
                out.append("<td>");
                String emplid = emplidCol < row.size() ? row.get(emplidCol).trim() : "";
                if (isValidEmployeeId(emplid)) {
                    out.append("<form method=\"post\" action=\"/workbench/hr/run\" class=\"hr-row-form\"")
                            .append(" data-hr-flow data-scene=\"profile\" data-label=\"人才画像\">")
                            .append("<input type=\"hidden\" name=\"").append(WorkbenchController.esc(csrfParam))
                            .append("\" value=\"").append(WorkbenchController.esc(csrfToken)).append("\">")
                            .append("<input type=\"hidden\" name=\"scene\" value=\"profile\">")
                            .append("<input type=\"hidden\" name=\"key\" value=\"").append(WorkbenchController.esc(emplid))
                            .append("\">")
                            .append("<button class=\"btn small secondary\" type=\"submit\">人才画像</button></form>");
                }
                out.append("</td>");
            }
            out.append("</tr>");
            i++;
        }
        out.append("</tbody></table></div>");
        return i;
    }

    private static boolean isValidEmployeeId(String value) {
        return !value.isEmpty() && value.length() <= 64 && !value.startsWith("-")
                && value.chars().noneMatch(ch -> (ch < 0x20 && ch != '\t' && ch != '\n' && ch != '\r') || ch == 0x7f);
    }

    static String inline(String text) {
        String safe = WorkbenchController.esc(text);
        safe = BOLD.matcher(safe).replaceAll("<strong>$1</strong>");
        safe = CODE.matcher(safe).replaceAll("<code>$1</code>");
        return safe;
    }
}
