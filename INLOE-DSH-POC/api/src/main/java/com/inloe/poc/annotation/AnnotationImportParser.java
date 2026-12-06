package com.inloe.poc.annotation;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 清单导入：Markdown 表格（## 分组 + | # | 条款 | 原文 | 后果类型 |）与 CSV。 */
final class AnnotationImportParser {

    private AnnotationImportParser() {
    }

    static List<AnnotationDtos.Item> parseMarkdown(String content) {
        List<AnnotationDtos.Item> items = new ArrayList<>();
        String group = "默认分组";
        for (String raw : content.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.startsWith("## ")) {
                group = cleanGroup(line.substring(3));
                continue;
            }
            if (!line.startsWith("|")) {
                continue;
            }
            List<String> cells = splitRow(line);
            if (cells.size() < 3 || isSeparator(cells) || isHeader(cells)) {
                continue;
            }
            String content0 = cells.get(2);
            if (content0.isBlank()) {
                continue;
            }
            int order = parseInt(cells.get(0), items.size() + 1);
            items.add(new AnnotationDtos.Item(null, group, cells.get(1), content0,
                    cells.size() > 3 ? cells.get(3) : null, null, true, order));
        }
        return items;
    }

    static List<AnnotationDtos.Item> parseCsv(String content) {
        List<List<String>> rows = parseCsvRows(content);
        if (rows.size() < 2) {
            return List.of();
        }
        Map<String, Integer> header = new HashMap<>();
        List<String> head = rows.get(0);
        for (int i = 0; i < head.size(); i++) {
            header.put(normalizeHeader(head.get(i)), i);
        }
        List<AnnotationDtos.Item> items = new ArrayList<>();
        for (int r = 1; r < rows.size(); r++) {
            List<String> row = rows.get(r);
            String content0 = cell(row, header, "content", "原文", "原文要点");
            if (content0 == null || content0.isBlank()) {
                continue;
            }
            items.add(new AnnotationDtos.Item(
                    null,
                    orDefault(cell(row, header, "group", "组", "分组"), "默认分组"),
                    cell(row, header, "clause", "条款", "条款号"),
                    content0,
                    cell(row, header, "consequence", "后果", "后果类型"),
                    cell(row, header, "keywords", "关键词"),
                    true,
                    items.size() + 1));
        }
        return items;
    }

    private static List<List<String>> parseCsvRows(String content) {
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < content.length(); i++) {
            char c = content.charAt(i);
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < content.length() && content.charAt(i + 1) == '"') {
                        cell.append('"');
                        i++;
                    } else {
                        quoted = false;
                    }
                } else {
                    cell.append(c);
                }
            } else if (c == '"') {
                quoted = true;
            } else if (c == ',') {
                row.add(cell.toString());
                cell.setLength(0);
            } else if (c == '\n' || c == '\r') {
                if (c == '\r' && i + 1 < content.length() && content.charAt(i + 1) == '\n') {
                    i++;
                }
                row.add(cell.toString());
                cell.setLength(0);
                rows.add(row);
                row = new ArrayList<>();
            } else {
                cell.append(c);
            }
        }
        if (cell.length() > 0 || !row.isEmpty()) {
            row.add(cell.toString());
            rows.add(row);
        }
        return rows;
    }

    private static List<String> splitRow(String line) {
        String body = line.substring(1);
        if (body.endsWith("|")) {
            body = body.substring(0, body.length() - 1);
        }
        List<String> cells = new ArrayList<>();
        for (String cell : body.split("\\|", -1)) {
            cells.add(cell.trim().replaceAll("^\\*\\*|\\*\\*$", "").trim());
        }
        return cells;
    }

    private static boolean isSeparator(List<String> cells) {
        return cells.stream().allMatch(c -> c.matches(":?-{2,}:?"));
    }

    private static boolean isHeader(List<String> cells) {
        String first = cells.get(0);
        return "#".equals(first) || "序号".equals(first) || "编号".equals(first);
    }

    private static String cleanGroup(String heading) {
        String value = heading
                .replaceAll("^第\\s*[一二三四五六七八九十0-9]+\\s*组\\s*[：:]?\\s*", "")
                .trim();
        return value.isEmpty() ? heading.trim() : value;
    }

    private static String normalizeHeader(String value) {
        return value == null ? "" : value.replace("\uFEFF", "").trim().toLowerCase(Locale.ROOT);
    }

    private static String cell(List<String> row, Map<String, Integer> header, String... names) {
        for (String name : names) {
            Integer index = header.get(name.toLowerCase(Locale.ROOT));
            if (index != null && index < row.size()) {
                return row.get(index).trim();
            }
        }
        return null;
    }

    private static String orDefault(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private static int parseInt(String value, int fallback) {
        try {
            return Integer.parseInt(value.trim());
        } catch (RuntimeException e) {
            return fallback;
        }
    }
}
