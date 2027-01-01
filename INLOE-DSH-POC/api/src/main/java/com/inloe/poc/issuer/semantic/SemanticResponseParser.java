package com.inloe.poc.issuer.semantic;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 模型输出 JSON 解析容错：
 * 代码块包裹/前后多余文字可剥离；字段缺失的条目丢弃；证据不在原文中的
 * 条目丢弃（无证据不报的机器校验）；规则编码不在预期集合内的条目丢弃
 * （防串条，也防模型自报映射条/汇总条造成双报——批量规则集只含主规则）。
 * 解析整体失败返回空列表，由调用方结合原文决定是否记未判定。
 */
public final class SemanticResponseParser {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private SemanticResponseParser() {
    }

    public static List<SemanticFinding> parse(String raw, SemanticRule expectedRule,
            String sourceText) {
        return parseBatch(raw,
                expectedRule == null ? List.of() : List.of(expectedRule), sourceText);
    }

    /** 批量解析：一次调用多条规则，findings 按 ruleCode 分条校验。 */
    public static List<SemanticFinding> parseBatch(String raw,
            Collection<SemanticRule> expectedRules, String sourceText) {
        Set<String> expectedCodes = expectedRules == null ? Set.of()
                : expectedRules.stream().map(SemanticRule::code).collect(Collectors.toSet());
        String json = extractJson(raw);
        if (json == null) {
            return List.of();
        }
        JsonNode root;
        try {
            root = MAPPER.readTree(json);
        } catch (Exception e) {
            return List.of();
        }
        JsonNode items = root.isArray() ? root : root.get("findings");
        if (items == null || !items.isArray()) {
            // 单条对象形态也接受
            items = root.has("evidenceQuote") || root.has("evidence")
                    ? MAPPER.createArrayNode().add(root) : null;
            if (items == null) {
                return List.of();
            }
        }
        List<SemanticFinding> out = new ArrayList<>();
        for (JsonNode item : items) {
            SemanticFinding finding = parseItem(item, expectedCodes, sourceText);
            if (finding != null) {
                out.add(finding);
            }
        }
        return List.copyOf(out);
    }

    private static SemanticFinding parseItem(JsonNode item, Set<String> expectedCodes,
            String sourceText) {
        if (item == null || !item.isObject()) {
            return null;
        }
        String ruleCode = text(item, "ruleCode", "rule_code", "code");
        String evidence = text(item, "evidenceQuote", "evidence", "quote");
        String reason = text(item, "reason");
        Double confidence = confidence(item.get("confidence"));
        if (ruleCode == null || evidence == null || reason == null || confidence == null) {
            return null; // 字段缺失丢弃
        }
        if (!expectedCodes.isEmpty() && !expectedCodes.contains(ruleCode.trim())) {
            return null; // 编码不在预期集合丢弃，防串条/防映射条双报
        }
        if (sourceText != null && !normalize(sourceText).contains(normalize(evidence))) {
            return null; // 证据非原文摘录丢弃
        }
        try {
            return new SemanticFinding(ruleCode, evidence, reason, confidence,
                    text(item, "dispositionSuggestion", "disposition"));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** 剥离 Markdown 代码块与 JSON 前后多余文字。 */
    static String extractJson(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String s = raw.trim();
        int objStart = s.indexOf('{');
        int arrStart = s.indexOf('[');
        int start = objStart < 0 ? arrStart
                : arrStart < 0 ? objStart : Math.min(objStart, arrStart);
        if (start < 0) {
            return null;
        }
        char close = s.charAt(start) == '{' ? '}' : ']';
        int end = s.lastIndexOf(close);
        if (end <= start) {
            return null;
        }
        return s.substring(start, end + 1);
    }

    private static String text(JsonNode item, String... fields) {
        for (String field : fields) {
            JsonNode v = item.get(field);
            if (v != null && v.isTextual() && !v.asText().isBlank()) {
                return v.asText().trim();
            }
        }
        return null;
    }

    private static Double confidence(JsonNode v) {
        if (v == null || v.isNull()) {
            return null;
        }
        double d;
        try {
            d = v.isNumber() ? v.asDouble() : Double.parseDouble(v.asText().trim());
        } catch (Exception e) {
            return null;
        }
        if (d > 1.0 && d <= 100.0) {
            d = d / 100.0; // 百分制容错
        }
        return (d < 0.0 || d > 1.0 || Double.isNaN(d)) ? null : d;
    }

    private static String normalize(String s) {
        return s.replaceAll("\\s+", "");
    }
}
