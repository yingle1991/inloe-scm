package com.inloe.poc.issuer.semantic;

/**
 * 按配置装配语义判定实现：
 * disabled → 未判定（不调用任何模型，也不冒充已判定）；
 * enabled + mode=mock → 确定性 mock（框架验证）；
 * enabled + mode=model → 真实 OpenAI 兼容端点，配置不全记未判定。
 */
public final class SemanticJudges {

    private SemanticJudges() {
    }

    public static SemanticJudge create(SemanticJudgeConfig config) {
        return create(config, null);
    }

    /** clientOverride 供测试注入假模型客户端；为 null 时按配置构建真实客户端。 */
    public static SemanticJudge create(SemanticJudgeConfig config, SemanticModelClient clientOverride) {
        if (config == null || !config.enabled()) {
            return (rule, segments) -> {
                SemanticJudgeResult nonPrimary = SemanticJudge.nonPrimaryResult(rule, "disabled");
                return nonPrimary != null ? nonPrimary : SemanticJudgeResult.unjudged(rule,
                        "语义判定未启用（disabled），记未判定", "disabled");
            };
        }
        if (config.isMock()) {
            return new MockSemanticJudge();
        }
        if (!config.modelConfigComplete()) {
            return (rule, segments) -> {
                SemanticJudgeResult nonPrimary = SemanticJudge.nonPrimaryResult(rule, "model");
                return nonPrimary != null ? nonPrimary : SemanticJudgeResult.unjudged(rule,
                        "语义判定模型配置不全（model/baseUrl/apiKeyRef），记未判定", "model");
            };
        }
        SemanticModelClient client = clientOverride != null
                ? clientOverride : new OpenAiCompatibleModelClient(config);
        return new ModelSemanticJudge(client);
    }

    /**
     * 全文分段（3000字/段）后跑 B 类全部 26 条，返回可落库的 CheckResult 列表。
     * 真实模型走预筛+按组打包（调用量见 SemanticBatchPlanner）；映射条归一 NA、
     * 汇总条由主规则命中派生，均不与主规则双报。disabled 时 23 条主规则记
     * UNJUDGED、映射条记 NA、汇总条记 UNJUDGED（轨迹完整，不冒充通过）。
     */
    public static java.util.List<com.inloe.poc.issuer.engine.CheckResult> judgeText(String text) {
        java.util.List<String> segments = new java.util.ArrayList<>();
        String t = text == null ? "" : text;
        for (int i = 0; i < t.length(); i += 3000) {
            segments.add(t.substring(i, Math.min(t.length(), i + 3000)));
        }
        if (segments.isEmpty()) segments.add("");
        java.util.List<com.inloe.poc.issuer.engine.CheckResult> out = new java.util.ArrayList<>();
        for (SemanticJudgeResult r : fromEnv().judgeAll(segments)) {
            out.addAll(r.toCheckResults());
        }
        return out;
    }

    /** 便捷入口：从环境变量装配（ISSUER_SEMANTIC_*）。 */
    public static SemanticJudge fromEnv() {
        return create(SemanticJudgeConfig.fromEnv());
    }
}
