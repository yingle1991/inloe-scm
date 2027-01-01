package com.inloe.poc.issuer.engine;

import com.inloe.poc.issuer.facts.DocumentFacts;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * A 类执行器框架：规则集快照载入 → 按执行器类型分发 → 结果归一。
 * 单条规则执行异常不拖垮整轮：记 unjudged（执行异常），覆盖声明如实反映。
 */
public final class RuleEngine {

    private final Map<RuleCheckpoint.ExecutorType, CheckpointExecutor> executors =
            new EnumMap<>(RuleCheckpoint.ExecutorType.class);

    public RuleEngine register(CheckpointExecutor executor) {
        executors.put(executor.type(), executor);
        return this;
    }

    /** P0 已实现的执行器集：A 类六型全覆盖（W2 补齐 keyword/completeness/cross_field）。 */
    public static RuleEngine defaultEngine() {
        return new RuleEngine()
                .register(new KeywordExecutor())
                .register(new NumericExecutor())
                .register(new DateIntervalExecutor())
                .register(new CompletenessExecutor())
                .register(new ScoreArithExecutor())
                .register(new CrossFieldExecutor());
    }

    public List<CheckResult> run(List<RuleCheckpoint> checkpoints, DocumentFacts facts) {
        List<CheckResult> results = new ArrayList<>();
        for (RuleCheckpoint cp : checkpoints) {
            CheckpointExecutor executor = executors.get(cp.executorType());
            if (executor == null) {
                results.add(CheckResult.unjudged(cp,
                        "执行器未实现：" + cp.executorType() + "（本轮未判定）"));
                continue;
            }
            try {
                results.add(executor.execute(cp, facts));
            } catch (RuntimeException e) {
                results.add(CheckResult.unjudged(cp, "执行异常：" + e.getMessage()));
            }
        }
        return results;
    }
}
