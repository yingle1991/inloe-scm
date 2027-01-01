package com.inloe.poc.issuer.engine;

import com.inloe.poc.issuer.facts.DocumentFacts;
import com.inloe.poc.issuer.facts.FactValue;
import com.inloe.poc.issuer.engine.CheckResult.Certainty;

/** A 类硬规则执行器（纯 Java、同步、毫秒级）。字段缺失记 unjudged，不猜。 */
public interface CheckpointExecutor {

    RuleCheckpoint.ExecutorType type();

    CheckResult execute(RuleCheckpoint checkpoint, DocumentFacts facts);

    /** 事实置信度低（推断/派生/模型抽取）时命中降为 suspect。 */
    default Certainty certaintyOf(FactValue... used) {
        for (FactValue f : used) {
            if (f != null && f.confidence() < 0.8) {
                return Certainty.SUSPECT;
            }
        }
        return Certainty.HARD;
    }
}
