package com.inloe.poc.web;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * 覆盖率 CSV 导出：逐条输出清单判定结果，含任务 ID 与清单版本；RFC4180 转义，带 BOM 方便 Excel。
 */
public final class CoverageCsvExporter {

    private static final String HEADER =
            "任务ID,清单标识,清单版本,条目ID,分组,条款号,条目内容,后果类型,判定,理由,原文定位";
    private static final String CRLF = "\r\n";
    private static final byte[] BOM = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};

    private CoverageCsvExporter() {
    }

    /** 结果没有清单判定时返回 null，由上层按“无覆盖率数据”处理。 */
    public static Result toCsv(String taskId, Map<String, Object> result) {
        Map<?, ?> checklist = asMap(result.get("checklist"));
        List<?> findings = asList(checklist.get("findings"));
        if (findings.isEmpty()) {
            return null;
        }
        String profileId = str(checklist.get("profileId"));
        String version = str(checklist.get("version"));
        StringBuilder csv = new StringBuilder(256 + findings.size() * 96);
        csv.append(HEADER).append(CRLF);
        for (Object raw : findings) {
            Map<?, ?> item = asMap(raw);
            csv.append(escape(taskId)).append(',')
                    .append(escape(profileId)).append(',')
                    .append(escape(version)).append(',')
                    .append(escape(str(item.get("itemId")))).append(',')
                    .append(escape(str(item.get("group")))).append(',')
                    .append(escape(str(item.get("clause")))).append(',')
                    .append(escape(str(item.get("content")))).append(',')
                    .append(escape(str(item.get("consequence")))).append(',')
                    .append(escape(verdictLabel(str(item.get("verdict"))))).append(',')
                    .append(escape(str(item.get("note")))).append(',')
                    .append(escape(evidenceText(asMap(item.get("evidence"))))).append(CRLF);
        }
        byte[] body = csv.toString().getBytes(StandardCharsets.UTF_8);
        byte[] withBom = new byte[BOM.length + body.length];
        System.arraycopy(BOM, 0, withBom, 0, BOM.length);
        System.arraycopy(body, 0, withBom, BOM.length, body.length);
        return new Result(withBom, findings.size());
    }

    private static String verdictLabel(String verdict) {
        return switch (verdict) {
            case "hit" -> "命中";
            case "miss" -> "未命中";
            case "na" -> "不适用";
            default -> "未判定";
        };
    }

    private static String evidenceText(Map<?, ?> evidence) {
        StringBuilder text = new StringBuilder();
        appendPart(text, str(evidence.get("section")));
        appendPart(text, str(evidence.get("page")));
        String quote = str(evidence.get("quote"));
        if (!quote.isEmpty()) {
            appendPart(text, "「" + quote + "」");
        }
        return text.toString();
    }

    private static void appendPart(StringBuilder text, String part) {
        if (part.isEmpty()) {
            return;
        }
        if (text.length() > 0) {
            text.append('；');
        }
        text.append(part);
    }

    private static Map<?, ?> asMap(Object value) {
        return value instanceof Map<?, ?> map ? map : Map.of();
    }

    private static List<?> asList(Object value) {
        return value instanceof List<?> list ? list : List.of();
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static String escape(String value) {
        if (value == null) {
            return "";
        }
        if (value.indexOf(',') < 0 && value.indexOf('"') < 0
                && value.indexOf('\n') < 0 && value.indexOf('\r') < 0) {
            return value;
        }
        return '"' + value.replace("\"", "\"\"") + '"';
    }

    public record Result(byte[] body, int rows) {
    }
}
