package com.inloe.poc.issuer.semantic;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;

/**
 * B 类双模型一致性复核（看板 #60）：主模型报疑似后，第二模型独立复核
 * 每条证据是否成立。一致保留置信，不一致降置信并在落库时降级人工确认；
 * 复核调用失败同样降置信，不冒充已复核。第二模型由
 * ISSUER_SEMANTIC_MODEL2/BASE_URL2 配置，未配时用同一端点同一模型独立
 * 对抗式复核（明示 same-model，不冒充异构双模型），不新增付费渠道。
 */
public final class DualModelReviewer {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final SemanticModelClient client;
    private final String label;
    private final ModelCallMeter meter;

    public DualModelReviewer(SemanticModelClient client, String label) {
        this(client, label, null);
    }

    public DualModelReviewer(SemanticModelClient client, String label,
            ModelCallMeter meter) {
        this.client = client;
        this.label = label == null ? "dual" : label;
        this.meter = meter;
    }

    public String label() { return label; }

    public List<SemanticFinding> review(SemanticRule rule, List<SemanticFinding> findings) {
        if (findings == null || findings.isEmpty() || client == null) {
            return findings == null ? List.of() : findings;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("你是采购文件审查的独立复核员。主判定模型对规则【")
          .append(rule.code()).append(" ").append(rule.ruleName())
          .append("】报了以下疑似，请逐条独立判断证据是否真能支撑疑似，")
          .append("存在合理性解释（兼容/续采/应急等）时判 disagree。只输出 JSON：")
          .append("{\"reviews\":[{\"index\":0,\"agree\":true,\"confidence\":0.0}]}\n");
        for (int i = 0; i < findings.size(); i++) {
            SemanticFinding f = findings.get(i);
            sb.append(i).append(". 证据：").append(f.evidenceQuote())
              .append("\n   理由：").append(f.reason()).append("\n");
        }
        try {
            String raw = callWithRetry(rule, sb.toString());
            JsonNode reviews = MAPPER.readTree(extractJson(raw)).path("reviews");
            List<SemanticFinding> out = new ArrayList<>();
            for (int i = 0; i < findings.size(); i++) {
                JsonNode r = find(reviews, i);
                if (r == null) {
                    out.add(findings.get(i).withReviewFailed());
                } else {
                    out.add(findings.get(i).withReview(
                            r.path("agree").asBoolean(false),
                            r.path("confidence").asDouble(0.5)));
                }
            }
            return out;
        } catch (Exception e) {
            return findings.stream().map(SemanticFinding::withReviewFailed).toList();
        }
    }

    /** 复核调用失败重试一次（#76），每次记入计量；两次都失败由调用方降置信。 */
    private String callWithRetry(SemanticRule rule, String prompt) throws Exception {
        Exception last = null;
        for (int attempt = 1; attempt <= 2; attempt++) {
            long start = System.nanoTime();
            try {
                SemanticModelClient.Completion c = client.completeWithUsage(prompt);
                if (meter != null) {
                    meter.record("review", label, rule.code(), attempt, true,
                            Math.max(0, (System.nanoTime() - start) / 1_000_000), c, null);
                }
                return c.content();
            } catch (Exception e) {
                last = e;
                if (meter != null) {
                    meter.record("review", label, rule.code(), attempt, false,
                            Math.max(0, (System.nanoTime() - start) / 1_000_000), null,
                            ModelSemanticJudge.describe(e));
                }
            }
        }
        throw last;
    }

    private static JsonNode find(JsonNode reviews, int index) {
        if (reviews != null && reviews.isArray()) {
            for (JsonNode r : reviews) {
                if (r.path("index").asInt(-1) == index) return r;
            }
            if (index < reviews.size()) return reviews.get(index);
        }
        return null;
    }

    private static String extractJson(String raw) {
        if (raw == null) return "{}";
        int a = raw.indexOf('{'), b = raw.lastIndexOf('}');
        return a >= 0 && b > a ? raw.substring(a, b + 1) : "{}";
    }
}
