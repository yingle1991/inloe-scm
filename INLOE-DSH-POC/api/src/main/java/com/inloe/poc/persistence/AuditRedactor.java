package com.inloe.poc.persistence;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 审计 detail 脱敏与截断（W3-E3）：写入前统一掩码邮箱/手机号与敏感键，超限只留摘要。
 */
public final class AuditRedactor {

    /** 默认保留上限：16KB，避免单条审计把库表撑爆。 */
    public static final int MAX_BYTES = 16 * 1024;

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String MASK = "***";
    private static final List<String> SENSITIVE_KEYWORDS = List.of(
            "password", "passwd", "secret", "token", "authorization", "credential");
    private static final Pattern EMAIL = Pattern.compile(
            "([A-Za-z0-9])[A-Za-z0-9._%+-]*@([A-Za-z0-9.-]+\\.[A-Za-z]{2,})");
    private static final Pattern PHONE = Pattern.compile("(?<!\\d)(1[3-9]\\d{9})(?!\\d)");

    private AuditRedactor() {
    }

    /**
     * 递归脱敏：Map/List 逐层遍历，字符串按邮箱/手机号掩码，敏感键的值一律替换为 {@code ***}。
     */
    public static Map<String, Object> redact(Map<String, Object> detail) {
        if (detail == null) {
            return new LinkedHashMap<>();
        }
        Map<String, Object> redacted = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : detail.entrySet()) {
            String key = entry.getKey();
            redacted.put(key, isSensitiveKey(key) ? MASK : redactValue(entry.getValue()));
        }
        return redacted;
    }

    /**
     * 脱敏后按 UTF-8 字节数截断；超限时返回脱敏摘要，摘要本身仍超限则进一步退化为最小结构。
     */
    public static Map<String, Object> redactAndTruncate(Map<String, Object> detail) {
        return redactAndTruncate(detail, MAX_BYTES);
    }

    public static Map<String, Object> redactAndTruncate(Map<String, Object> detail, int maxBytes) {
        if (detail == null) {
            return null;
        }
        Map<String, Object> redacted = redact(detail);
        int originalBytes = utf8Bytes(toJson(redacted));
        if (originalBytes <= maxBytes) {
            return redacted;
        }

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("truncated", true);
        summary.put("originalBytes", originalBytes);
        summary.put("keys", new ArrayList<>(redacted.keySet()));
        if (utf8Bytes(toJson(summary)) <= maxBytes) {
            return summary;
        }

        Map<String, Object> minimal = new LinkedHashMap<>();
        minimal.put("truncated", true);
        minimal.put("originalBytes", originalBytes);
        return minimal;
    }

    private static Object redactValue(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> nested = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                String key = String.valueOf(entry.getKey());
                nested.put(key, isSensitiveKey(key) ? MASK : redactValue(entry.getValue()));
            }
            return nested;
        }
        if (value instanceof List<?> list) {
            List<Object> copy = new ArrayList<>(list.size());
            for (Object item : list) {
                copy.add(redactValue(item));
            }
            return copy;
        }
        if (value instanceof String text) {
            return maskText(text);
        }
        return value;
    }

    private static String maskText(String text) {
        String masked = EMAIL.matcher(text).replaceAll("$1" + MASK + "@$2");
        return PHONE.matcher(masked).replaceAll(match -> {
            String digits = match.group();
            return digits.substring(0, 3) + "****" + digits.substring(7);
        });
    }

    private static boolean isSensitiveKey(String key) {
        if (key == null) {
            return false;
        }
        String lower = key.toLowerCase(Locale.ROOT);
        for (String keyword : SENSITIVE_KEYWORDS) {
            if (lower.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    private static String toJson(Map<String, Object> value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            return "{}";
        }
    }

    private static int utf8Bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8).length;
    }
}
