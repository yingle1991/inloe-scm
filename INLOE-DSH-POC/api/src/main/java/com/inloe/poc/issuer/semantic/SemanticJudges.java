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
        return create(config, null, null);
    }

    public static SemanticJudge create(SemanticJudgeConfig config, ModelCallMeter meter) {
        return create(config, null, meter);
    }

    public static SemanticJudge create(SemanticJudgeConfig config,
            SemanticModelClient clientOverride) {
        return create(config, clientOverride, null);
    }

    /** clientOverride 供测试注入假模型客户端；为 null 时按配置构建真实客户端。 */
    public static SemanticJudge create(SemanticJudgeConfig config, SemanticModelClient clientOverride,
            ModelCallMeter meter) {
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
        // 双模型复核默认开（ISSUER_SEMANTIC_DUAL=false 可关）；第二模型未配
        // 时同端点同模型独立复核并明示，不新增付费渠道。
        DualModelReviewer reviewer = null;
        if (!"false".equalsIgnoreCase(System.getenv("ISSUER_SEMANTIC_DUAL"))) {
            String model2 = System.getenv("ISSUER_SEMANTIC_MODEL2");
            String base2 = System.getenv("ISSUER_SEMANTIC_BASE_URL2");
            if (model2 != null && !model2.isBlank()) {
                SemanticJudgeConfig c2 = new SemanticJudgeConfig(true,
                        SemanticJudgeConfig.MODE_MODEL, model2,
                        base2 == null || base2.isBlank() ? config.baseUrl() : base2,
                        "env:ISSUER_SEMANTIC_API_KEY2");
                reviewer = new DualModelReviewer(
                        clientOverride != null ? clientOverride
                                : new OpenAiCompatibleModelClient(c2), "dual-model", meter);
            } else {
                reviewer = new DualModelReviewer(client, "dual-same-model", meter);
            }
        }
        return new ModelSemanticJudge(client, reviewer, meter);
    }

    /**
     * 全文分段（3000字/段）后跑 B 类全部 27 条，返回可落库的 CheckResult 列表。
     * 真实模型走预筛+按组打包（调用量见 SemanticBatchPlanner）；映射条归一 NA、
     * 汇总条由主规则命中派生，均不与主规则双报。disabled 时 24 条主规则记
     * UNJUDGED、映射条记 NA、汇总条记 UNJUDGED（轨迹完整，不冒充通过）。
     */
    /** 带计量的判定结果：CheckResult 列表 + 本轮模型调用计量（#76）。 */
    public record MeteredResults(
            java.util.List<com.inloe.poc.issuer.engine.CheckResult> results,
            ModelCallMeter meter) {
    }

    public static MeteredResults judgeTextMetered(String text) {
        ModelCallMeter meter = new ModelCallMeter();
        java.util.List<String> segments = new java.util.ArrayList<>();
        String t = text == null ? "" : text;
        for (int i = 0; i < t.length(); i += 3000) {
            segments.add(t.substring(i, Math.min(t.length(), i + 3000)));
        }
        if (segments.isEmpty()) segments.add("");
        java.util.List<com.inloe.poc.issuer.engine.CheckResult> out = new java.util.ArrayList<>();
        for (SemanticJudgeResult r : create(SemanticJudgeConfig.fromEnv(), meter)
                .judgeAll(segments)) {
            out.addAll(r.toCheckResults());
        }
        return new MeteredResults(out, meter);
    }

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
