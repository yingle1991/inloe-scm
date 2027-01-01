package com.inloe.poc.issuer.semantic;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 批量调用规划（成本控制核心）：不用 24 条主规则 × 每段逐条调用，
 * 而是「关键词预筛 + 按组打包」两步降本：
 *
 * <ol>
 *   <li>预筛：每组主规则带预筛关键词，片段命中组内任一关键词才算该组
 *       候选片段；无候选片段的组整组不调用（组内规则记「预筛未召回」
 *       已判定无疑似，口径在结果 message 中明示，不冒充全文判定）；</li>
 *   <li>打包：同组规则上下文相近（如一致性组需资格/评分/合同跨片段对照），
 *       候选片段按原文顺序合并、每批上限 {@link #MAX_BATCH_CHARS} 字，
 *       一批一次调用同时判定组内全部主规则，模型按 ruleCode 分条输出。</li>
 * </ol>
 *
 * <p>调用量级：全文 10–27 段（3000 字/段）时逐条口径为 23×段数
 * ≈ 230–621 次；本规划为 6 组 × 每组候选批数，候选片段占三到五成时
 * 约 6–18 次。代价：预筛可能漏召回（关键词未覆盖的表述），召回率需
 * 真实样本回测后调关键词；一致性类规则跨批对照不到时靠提示词降置信。
 */
public final class SemanticBatchPlanner {

    /** 每批候选片段合并上限（字）：约 3 个 3000 字片段，兼顾上下文与单次成本。 */
    public static final int MAX_BATCH_CHARS = 9000;

    public static final String SEGMENT_SEPARATOR = "\n---片段分隔---\n";

    private SemanticBatchPlanner() {
    }

    /** 一次模型调用的规划：同组主规则 + 合并后的候选片段文本。 */
    public record Batch(SemanticRule.Group group, List<SemanticRule> rules, String text) {
    }

    /** judgeAll 规划：全部批次 + 无候选片段（不调用）的组。 */
    public record Plan(List<Batch> batches, List<SemanticRule.Group> skippedGroups) {
    }

    /** 按组规划 judgeAll 的全部批次。 */
    public static Plan planAll(List<String> segments) {
        List<Batch> batches = new ArrayList<>();
        List<SemanticRule.Group> skipped = new ArrayList<>();
        for (SemanticRule.Group group : SemanticRule.Group.values()) {
            List<SemanticRule> rules = SemanticRule.primaryRules().stream()
                    .filter(r -> r.group() == group).toList();
            if (rules.isEmpty()) {
                continue;
            }
            List<String> candidates = candidateSegments(rules, segments);
            if (candidates.isEmpty()) {
                skipped.add(group);
                continue;
            }
            for (String text : chunk(candidates)) {
                batches.add(new Batch(group, rules, text));
            }
        }
        return new Plan(List.copyOf(batches), List.copyOf(skipped));
    }

    /** 单条规则规划：只召回命中本条关键词的片段，分批打包（规则集只有本条）。 */
    public static List<Batch> planSingle(SemanticRule rule, List<String> segments) {
        List<String> candidates = candidateSegments(List.of(rule), segments);
        return chunk(candidates).stream()
                .map(text -> new Batch(rule.group(), List.of(rule), text))
                .toList();
    }

    /** 命中任一规则预筛关键词的片段（保持原文顺序、去空白段）。 */
    static List<String> candidateSegments(List<SemanticRule> rules, List<String> segments) {
        if (segments == null) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String segment : segments) {
            if (segment == null || segment.isBlank()) {
                continue;
            }
            if (rules.stream().anyMatch(r -> r.prescreenHit(segment))) {
                out.add(segment);
            }
        }
        return out;
    }

    /** 候选片段按顺序合并分批，单批不超过上限（单个超长片段自成一批）。 */
    static List<String> chunk(List<String> candidates) {
        List<String> out = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String segment : candidates) {
            if (current.length() > 0
                    && current.length() + SEGMENT_SEPARATOR.length() + segment.length()
                            > MAX_BATCH_CHARS) {
                out.add(current.toString());
                current.setLength(0);
            }
            if (current.length() > 0) {
                current.append(SEGMENT_SEPARATOR);
            }
            current.append(segment);
        }
        if (current.length() > 0) {
            out.add(current.toString());
        }
        return out;
    }

    /** 规划摘要（组 → 批数），供日志/汇报说明调用量，不含文档内容。 */
    public static Map<String, Integer> summarize(Plan plan) {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (Batch batch : plan.batches()) {
            out.merge(batch.group().label(), 1, Integer::sum);
        }
        return out;
    }
}
