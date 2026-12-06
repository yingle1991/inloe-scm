package com.inloe.poc.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * W3-E3 审计脱敏：邮箱/手机号掩码、敏感键打码、detail 超 16KB 截断。
 */
class AuditRedactorTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void masksEmailAndPhoneInNestedMapAndList() {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("contact", "zhang.san@example.com 联系 13812345678");
        detail.put("items", List.of(
                Map.of("email", "li.si@inloe.cn", "note", "电话 18600001111"),
                "plain text"));

        Map<String, Object> redacted = AuditRedactor.redact(detail);

        String json = write(redacted);
        assertThat(json)
                .contains("z***@example.com")
                .contains("138****5678")
                .contains("l***@inloe.cn")
                .contains("186****1111")
                .doesNotContain("zhang.san@example.com", "13812345678", "li.si@inloe.cn", "18600001111");
    }

    @Test
    void masksSensitiveKeysOfAnyType() {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("password", "p@ssw0rd");
        detail.put("apiToken", "tok_live_123");
        detail.put("Authorization", Map.of("bearer", "abc.def"));
        detail.put("clientSecret", 42);
        detail.put("credentialId", "cred-1");
        detail.put("nested", Map.of("dbPassword", "db-secret"));

        Map<String, Object> redacted = AuditRedactor.redact(detail);

        assertThat(redacted).containsEntry("password", "***");
        assertThat(redacted).containsEntry("apiToken", "***");
        assertThat(redacted).containsEntry("Authorization", "***");
        assertThat(redacted).containsEntry("clientSecret", "***");
        assertThat(redacted).containsEntry("credentialId", "***");
        assertThat(write(redacted)).doesNotContain("p@ssw0rd", "tok_live_123", "abc.def", "db-secret");
        assertThat(((Map<?, ?>) redacted.get("nested")).get("dbPassword")).isEqualTo("***");
    }

    @Test
    void keepsOrdinaryValuesUntouchedAndHandlesNull() {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("taskType", "bid-review");
        detail.put("toolCallCount", 3);
        detail.put("empty", null);

        Map<String, Object> redacted = AuditRedactor.redact(detail);

        assertThat(redacted).containsEntry("taskType", "bid-review");
        assertThat(redacted).containsEntry("toolCallCount", 3);
        assertThat(redacted).containsKey("empty");
        assertThat(redacted.get("empty")).isNull();
        assertThat(AuditRedactor.redact(null)).isEmpty();
        assertThat(AuditRedactor.redactAndTruncate(null)).isNull();
    }

    @Test
    void smallDetailIsNotTruncated() {
        Map<String, Object> detail = Map.of("taskType", "bid-review", "result", "SUCCESS");

        Map<String, Object> result = AuditRedactor.redactAndTruncate(detail);

        assertThat(result).doesNotContainKey("truncated");
        assertThat(result).isEqualTo(detail);
    }

    @Test
    void oversizedDetailBecomesValidJsonSummaryWithoutLeaks() throws Exception {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("taskType", "bid-review");
        detail.put("password", "super-secret-value");
        detail.put("transcript", "x".repeat(20 * 1024));

        Map<String, Object> result = AuditRedactor.redactAndTruncate(detail);

        assertThat(result).containsEntry("truncated", true);
        assertThat(result.get("originalBytes")).isInstanceOf(Integer.class);
        assertThat((Integer) result.get("originalBytes")).isGreaterThan(16 * 1024);
        assertThat(result).containsEntry("keys", List.of("taskType", "password", "transcript"));

        String json = write(result);
        assertThat(json).doesNotContain("super-secret-value");
        assertThat(mapper.readValue(json, Map.class)).containsEntry("truncated", true);
        assertThat(json.getBytes(java.nio.charset.StandardCharsets.UTF_8)).hasSizeLessThanOrEqualTo(16 * 1024);
    }

    @Test
    void oversizedSummaryFallsBackToMinimalStructure() throws Exception {
        Map<String, Object> detail = new LinkedHashMap<>();
        for (int i = 0; i < 500; i++) {
            detail.put("k" + i + "-" + "n".repeat(100), "v");
        }

        Map<String, Object> result = AuditRedactor.redactAndTruncate(detail, 1024);

        assertThat(result).containsEntry("truncated", true);
        assertThat(result).containsKey("originalBytes");
        assertThat(result).doesNotContainKey("keys");
        String json = write(result);
        assertThat(json.getBytes(java.nio.charset.StandardCharsets.UTF_8)).hasSizeLessThanOrEqualTo(1024);
    }

    private String write(Map<String, Object> value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
