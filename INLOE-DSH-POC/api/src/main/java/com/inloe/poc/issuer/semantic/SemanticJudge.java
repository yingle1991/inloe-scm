package com.inloe.poc.issuer.semantic;

import java.util.List;

/**
 * B 类语义判定接口。输入文档文本片段（已分段），输出疑似列表。
 * 实现约束：只报疑似、证据必须原文摘录、无证据不报、绝不定性；
 * 未启用或无法判定时返回 UNJUDGED，不得用空列表冒充已判定通过。
 */
public interface SemanticJudge {

    SemanticJudgeResult judge(SemanticRule rule, List<String> segments);

    default List<SemanticJudgeResult> judgeAll(List<String> segments) {
        return List.of(
                judge(SemanticRule.BRAND_MODEL, segments),
                judge(SemanticRule.TAILORED_PARAMS, segments));
    }
}
