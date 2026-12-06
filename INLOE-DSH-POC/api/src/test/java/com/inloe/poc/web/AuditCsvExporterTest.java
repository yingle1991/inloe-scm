package com.inloe.poc.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.inloe.poc.persistence.AuditEntry;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * W3-E3 审计 CSV 导出：BOM、中文表头、RFC4180 转义与行数上限。
 */
class AuditCsvExporterTest {

    @Test
    void writesBomAndChineseHeader() {
        byte[] csv = AuditCsvExporter.toCsv(List.of());

        assertThat(csv[0]).isEqualTo((byte) 0xEF);
        assertThat(csv[1]).isEqualTo((byte) 0xBB);
        assertThat(csv[2]).isEqualTo((byte) 0xBF);
        String text = new String(csv, 3, csv.length - 3, StandardCharsets.UTF_8);
        assertThat(text).isEqualTo("时间,操作人,类型,动作,对象,详情\r\n");
    }

    @Test
    void formatsTimeInShanghaiAndSerializesDetailCompactly() {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("result", "SUCCESS");
        detail.put("rows", 2);
        AuditEntry entry = new AuditEntry(
                "aud_1", "usr_admin", "HUMAN", "TASK_CREATED", "task_1", detail,
                Instant.parse("2026-12-05T01:02:03Z"));

        String text = body(AuditCsvExporter.toCsv(List.of(entry)));

        assertThat(text).contains("2026-12-05 09:02:03,usr_admin,HUMAN,TASK_CREATED,task_1,");
        assertThat(text).contains("{\"\"result\"\":\"\"SUCCESS\"\",\"\"rows\"\":2}");
        assertThat(text).endsWith("\r\n");
    }

    @Test
    void escapesCommaQuoteAndNewline() {
        AuditEntry entry = new AuditEntry(
                "aud_1", "a,b", "HUMAN", "TASK_CREATED", "o\"x",
                Map.of("note", "line1\nline2, v"), Instant.parse("2026-12-05T00:00:00Z"));

        String text = body(AuditCsvExporter.toCsv(List.of(entry)));

        assertThat(text).contains("\"a,b\"");
        assertThat(text).contains("\"o\"\"x\"");
        assertThat(text).contains("\"{\"\"note\"\":\"\"line1");
        assertThat(text).contains("line2, v\"\"}\"");
    }

    @Test
    void capsAtTenThousandRows() {
        List<AuditEntry> entries = new ArrayList<>();
        for (int i = 0; i < 10005; i++) {
            entries.add(new AuditEntry(
                    "aud_" + i, "usr_admin", "HUMAN", "TASK_CREATED", "task_" + i,
                    Map.of(), Instant.parse("2026-12-05T00:00:00Z")));
        }

        String text = body(AuditCsvExporter.toCsv(entries));

        long lines = text.chars().filter(c -> c == '\n').count();
        assertThat(lines).isEqualTo(1 + AuditCsvExporter.MAX_ROWS);
        assertThat(text).contains("task_9999").doesNotContain("task_10000,");
    }

    @Test
    void handlesNullListAndNullFields() {
        String text = body(AuditCsvExporter.toCsv(null));
        assertThat(text).isEqualTo("时间,操作人,类型,动作,对象,详情\r\n");

        AuditEntry entry = new AuditEntry("aud_1", null, null, null, null, null, null);
        assertThat(body(AuditCsvExporter.toCsv(List.of(entry)))).contains("\r\n,,,,,\r\n");
    }

    private static String body(byte[] csv) {
        return new String(csv, 3, csv.length - 3, StandardCharsets.UTF_8);
    }
}
