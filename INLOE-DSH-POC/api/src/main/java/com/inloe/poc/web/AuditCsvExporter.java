package com.inloe.poc.web;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.inloe.poc.persistence.AuditEntry;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 审计 CSV 导出（W3-E3）：带 BOM 方便 Excel 识别，RFC4180 转义，行数做防御性上限。
 */
public final class AuditCsvExporter {

    /** 单次导出行数上限，与查询解析的导出 size 保持一致。 */
    static final int MAX_ROWS = 10000;

    private static final String HEADER = "时间,操作人,类型,动作,对象,详情";
    private static final String CRLF = "\r\n";
    private static final byte[] BOM = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
    private static final DateTimeFormatter TIME_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.of("Asia/Shanghai"));
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private AuditCsvExporter() {
    }

    /**
     * 生成 UTF-8 CSV 字节：BOM + 中文表头 + 数据行，字段按 RFC4180 转义。
     */
    public static byte[] toCsv(List<AuditEntry> entries) {
        StringBuilder csv = new StringBuilder(256);
        csv.append(HEADER).append(CRLF);
        int rows = entries == null ? 0 : Math.min(entries.size(), MAX_ROWS);
        for (int i = 0; i < rows; i++) {
            AuditEntry entry = entries.get(i);
            csv.append(escape(entry.at() == null ? "" : TIME_FORMAT.format(entry.at()))).append(',')
                    .append(escape(entry.actor())).append(',')
                    .append(escape(entry.actorType())).append(',')
                    .append(escape(entry.action())).append(',')
                    .append(escape(entry.object())).append(',')
                    .append(escape(compactJson(entry.detail()))).append(CRLF);
        }

        byte[] body = csv.toString().getBytes(StandardCharsets.UTF_8);
        byte[] result = new byte[BOM.length + body.length];
        System.arraycopy(BOM, 0, result, 0, BOM.length);
        System.arraycopy(body, 0, result, BOM.length, body.length);
        return result;
    }

    private static String compactJson(Object detail) {
        if (detail == null) {
            return "";
        }
        try {
            return MAPPER.writeValueAsString(detail);
        } catch (JsonProcessingException e) {
            return "{}";
        }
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
}
