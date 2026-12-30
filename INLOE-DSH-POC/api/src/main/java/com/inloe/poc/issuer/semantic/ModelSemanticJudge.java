package com.inloe.poc.issuer.semantic;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 真实模型语义判定：关键词预筛 + 按组打包批量调用（见 SemanticBatchPlanner），
 * 避免 23 条主规则 × 每段逐条调用。judgeAll 一次规划全部批次，
 * 每批一次调用判定同组全部主规则；judge 单条只召回命中本条关键词的片段。
 *
 * <p>失败口径：某批调用失败则该组规则整组记未判定（不用部分批次结果
 * 冒充已判定），其他组不受影响；无可用片段整表记未判定；
 * 预筛无候选片段的组不调用，记已判定无疑似并在 message 明示预筛口径。
 */
public final class ModelSemanticJudge implements SemanticJudge {

    public static final String SOURCE = "model";

    private final SemanticModelClient client;

    public ModelSemanticJudge(SemanticModelClient client) {
        this.client = client;
    }

    @Override
    public SemanticJudgeResult judge(SemanticRule rule, List<String> segments) {
        SemanticJudgeResult nonPrimary = SemanticJudge.nonPrimaryResult(rule, SOURCE);
        if (nonPrimary != null) {
            return nonPrimary;
        }
        if (client == null) {
            return SemanticJudgeResult.unjudged(rule, "真实模型未接入，记未判定", SOURCE);
        }
        if (noUsableSegments(segments)) {
            return SemanticJudgeResult.unjudged(rule, "无可用文档片段，记未判定", SOURCE);
        }
        List<SemanticBatchPlanner.Batch> batches =
                SemanticBatchPlanner.planSingle(rule, segments);
        if (batches.isEmpty()) {
            return prescreenMiss(rule);
        }
        Map<String, SemanticFinding> byEvidence = new LinkedHashMap<>();
        for (SemanticBatchPlanner.Batch batch : batches) {
            List<SemanticFinding> findings;
            try {
                findings = callBatch(batch);
            } catch (Exception e) {
                return SemanticJudgeResult.unjudged(rule, failureMessage(e), SOURCE);
            }
            for (SemanticFinding f : findings) {
                byEvidence.putIfAbsent(f.evidenceQuote(), f);
            }
        }
        return SemanticJudgeResult.judged(rule, new ArrayList<>(byEvidence.values()), SOURCE);
    }

    @Override
    public List<SemanticJudgeResult> judgeAll(List<String> segments) {
        Map<String, SemanticJudgeResult> primary = new LinkedHashMap<>();
        if (client == null || noUsableSegments(segments)) {
            String reason = client == null
                    ? "真实模型未接入，记未判定" : "无可用文档片段，记未判定";
            for (SemanticRule rule : SemanticRule.primaryRules()) {
                primary.put(rule.code(), SemanticJudgeResult.unjudged(rule, reason, SOURCE));
            }
            return SemanticJudge.assembleAll(primary);
        }

        SemanticBatchPlanner.Plan plan = SemanticBatchPlanner.planAll(segments);
        // 组 -> 规则编码 -> 证据去重后的疑似；组失败则整组未判定
        Map<SemanticRule.Group, Map<String, Map<String, SemanticFinding>>> byGroup =
                new LinkedHashMap<>();
        Map<SemanticRule.Group, String> groupFailure = new LinkedHashMap<>();
        for (SemanticBatchPlanner.Batch batch : plan.batches()) {
            if (groupFailure.containsKey(batch.group())) {
                continue; // 该组已失败，不再浪费调用
            }
            List<SemanticFinding> findings;
            try {
                findings = callBatch(batch);
            } catch (Exception e) {
                groupFailure.put(batch.group(), failureMessage(e));
                continue;
            }
            Map<String, Map<String, SemanticFinding>> byRule =
                    byGroup.computeIfAbsent(batch.group(), g -> new LinkedHashMap<>());
            for (SemanticFinding f : findings) {
                byRule.computeIfAbsent(f.ruleCode(), c -> new LinkedHashMap<>())
                        .putIfAbsent(f.evidenceQuote(), f);
            }
        }

        for (SemanticRule rule : SemanticRule.primaryRules()) {
            if (plan.skippedGroups().contains(rule.group())) {
                primary.put(rule.code(), prescreenMiss(rule));
            } else if (groupFailure.containsKey(rule.group())) {
                primary.put(rule.code(), SemanticJudgeResult.unjudged(
                        rule, groupFailure.get(rule.group()), SOURCE));
            } else {
                Map<String, SemanticFinding> findings = byGroup
                        .getOrDefault(rule.group(), Map.of())
                        .getOrDefault(rule.code(), Map.of());
                primary.put(rule.code(), SemanticJudgeResult.judged(
                        rule, new ArrayList<>(findings.values()), SOURCE));
            }
        }
        return SemanticJudge.assembleAll(primary);
    }

    private List<SemanticFinding> callBatch(SemanticBatchPlanner.Batch batch) throws Exception {
        String raw = client.complete(SemanticPrompts.buildBatch(batch.rules(), batch.text()));
        return SemanticResponseParser.parseBatch(raw, batch.rules(), batch.text());
    }

    private static SemanticJudgeResult prescreenMiss(SemanticRule rule) {
        return SemanticJudgeResult.judged(rule, List.of(), SOURCE,
                "关键词预筛未召回相关片段，未送模型判定（预筛口径：仅表示未命中预筛词，"
                        + "不作合规定性；召回率待真实样本回测）");
    }

    private static String failureMessage(Exception e) {
        return "模型调用失败，记未判定（" + e.getClass().getSimpleName()
                + ": " + String.valueOf(e.getMessage()) + "）";
    }

    private static boolean noUsableSegments(List<String> segments) {
        return segments == null
                || segments.stream().allMatch(s -> s == null || s.isBlank());
    }
}
