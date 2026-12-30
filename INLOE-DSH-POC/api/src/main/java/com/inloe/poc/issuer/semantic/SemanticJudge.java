package com.inloe.poc.issuer.semantic;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * B 类语义判定接口。输入文档文本片段（已分段），输出疑似列表。
 * 实现约束：只报疑似、证据必须原文摘录、无证据不报、绝不定性；
 * 未启用或无法判定时返回 UNJUDGED，不得用空列表冒充已判定通过。
 *
 * <p>judgeAll 返回全部 26 条结果（与标注表 B 类一一对应）：
 * 23 条主规则独立判定；2 条映射条（4.1.1/4.1.4）返回 MAPPED 占位
 * （归一 NA，不与主规则双报）；1 条汇总条（1.2.6）由倾向性主规则
 * 命中派生，不单独判定。
 */
public interface SemanticJudge {

    SemanticJudgeResult judge(SemanticRule rule, List<String> segments);

    /**
     * 默认实现：逐条主规则调用 judge（mock/disabled 零费用可用；
     * 真实模型实现应覆写为分组打包+预筛，见 ModelSemanticJudge，
     * 避免 23 条 × 每段逐条调用的成本爆炸）。
     */
    default List<SemanticJudgeResult> judgeAll(List<String> segments) {
        Map<String, SemanticJudgeResult> primary = new LinkedHashMap<>();
        for (SemanticRule rule : SemanticRule.primaryRules()) {
            primary.put(rule.code(), judge(rule, segments));
        }
        return assembleAll(primary);
    }

    /**
     * 把 23 条主规则结果组装为 26 条完整结果：补映射条占位、派生汇总条，
     * 按枚举顺序（标注表编码顺序）返回。模型批量实现与默认实现共用，
     * 保证去重口径只有一处。
     */
    static List<SemanticJudgeResult> assembleAll(Map<String, SemanticJudgeResult> primaryByCode) {
        String source = primaryByCode.values().stream()
                .map(SemanticJudgeResult::source).findFirst().orElse("unknown");
        List<SemanticJudgeResult> out = new ArrayList<>();
        for (SemanticRule rule : SemanticRule.values()) {
            if (rule.isPrimary()) {
                SemanticJudgeResult r = primaryByCode.get(rule.code());
                out.add(r != null ? r : SemanticJudgeResult.unjudged(
                        rule, "主规则结果缺失，记未判定", source));
            } else if (rule.isMapped()) {
                out.add(SemanticJudgeResult.mapped(rule, source));
            } else {
                out.add(deriveSummary(rule, primaryByCode, source));
            }
        }
        return List.copyOf(out);
    }

    /**
     * 1.2.6 汇总派生：倾向性主规则（1.1.3/1.2.1/1.2.3/1.2.5/4.1.5）
     * 命中 ≥2 条才形成汇总疑似（证据复用首条命中原文，理由列明来源编码，
     * 置信取命中置信均值且封顶 0.6）；命中不足但有主规则未判定时记未判定，
     * 不用汇总 PASS 掩盖未判定；全部已判定且命中 &lt;2 条记已判定无汇总疑似。
     */
    static SemanticJudgeResult deriveSummary(SemanticRule summaryRule,
            Map<String, SemanticJudgeResult> primaryByCode, String source) {
        List<SemanticJudgeResult> hits = new ArrayList<>();
        boolean anyUnjudged = false;
        for (String code : SemanticRule.TENDENCY_PRIMARY_CODES) {
            SemanticJudgeResult r = primaryByCode.get(code);
            if (r == null || r.status() == SemanticJudgeResult.Status.UNJUDGED) {
                anyUnjudged = true;
            } else if (!r.findings().isEmpty()) {
                hits.add(r);
            }
        }
        if (hits.size() >= 2) {
            double avg = hits.stream()
                    .flatMap(r -> r.findings().stream())
                    .mapToDouble(SemanticFinding::confidence).average().orElse(0.5);
            String codes = String.join("、",
                    hits.stream().map(r -> r.rule().code()).toList());
            SemanticFinding finding = new SemanticFinding(summaryRule.code(),
                    hits.get(0).findings().get(0).evidenceQuote(),
                    "汇总标签：倾向性主规则 " + codes + " 均出现疑似，整体呈现倾向性，"
                            + "需人工结合各主规则证据核对（本条不单独判定，保留方式待法务确认）",
                    Math.min(avg, 0.6), null);
            return SemanticJudgeResult.judged(summaryRule, List.of(finding), source,
                    "汇总派生疑似（来源主规则 " + codes + "），待人工确认");
        }
        if (anyUnjudged) {
            return SemanticJudgeResult.unjudged(summaryRule,
                    "汇总条不单独判定；倾向性主规则存在未判定且命中不足 2 条，汇总记未判定",
                    source);
        }
        return SemanticJudgeResult.judged(summaryRule, List.of(), source,
                "汇总标签未触发：倾向性主规则命中不足 2 条（不作合规定性）");
    }

    /** 映射/汇总条被单独调用时的统一口径（各实现 judge() 先走这里）。 */
    static SemanticJudgeResult nonPrimaryResult(SemanticRule rule, String source) {
        if (rule.isMapped()) {
            return SemanticJudgeResult.mapped(rule, source);
        }
        if (rule.isSummaryOnly()) {
            return SemanticJudgeResult.unjudged(rule,
                    "汇总条不单独判定，请走 judgeAll 由倾向性主规则命中派生", source);
        }
        return null;
    }
}
