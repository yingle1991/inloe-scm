package com.inloe.poc.issuer.semantic;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 真实模型语义判定：逐片段组装提示词 → 模型调用 → JSON 容错解析
 * （含证据原文校验）。任一片段调用失败则整条记未判定，
 * 不用部分结果冒充已判定；无片段同样记未判定。
 */
public final class ModelSemanticJudge implements SemanticJudge {

    public static final String SOURCE = "model";

    private final SemanticModelClient client;

    public ModelSemanticJudge(SemanticModelClient client) {
        this.client = client;
    }

    @Override
    public SemanticJudgeResult judge(SemanticRule rule, List<String> segments) {
        if (client == null) {
            return SemanticJudgeResult.unjudged(rule, "真实模型未接入，记未判定", SOURCE);
        }
        if (segments == null || segments.stream().allMatch(s -> s == null || s.isBlank())) {
            return SemanticJudgeResult.unjudged(rule, "无可用文档片段，记未判定", SOURCE);
        }
        Map<String, SemanticFinding> byEvidence = new LinkedHashMap<>();
        for (String segment : segments) {
            if (segment == null || segment.isBlank()) {
                continue;
            }
            String raw;
            try {
                raw = client.complete(SemanticPrompts.build(rule, segment));
            } catch (Exception e) {
                return SemanticJudgeResult.unjudged(rule,
                        "模型调用失败，记未判定（" + e.getClass().getSimpleName() + ": " + String.valueOf(e.getMessage()) + "）", SOURCE);
            }
            for (SemanticFinding finding : SemanticResponseParser.parse(raw, rule, segment)) {
                byEvidence.putIfAbsent(finding.evidenceQuote(), finding);
            }
        }
        return SemanticJudgeResult.judged(rule, new ArrayList<>(byEvidence.values()), SOURCE);
    }
}
