package com.inloe.poc.issuer;

import com.inloe.poc.issuer.engine.CheckResult;
import com.inloe.poc.issuer.engine.RuleCatalog;
import com.inloe.poc.issuer.engine.RuleEngine;
import com.inloe.poc.issuer.facts.DocumentFactExtractor;
import com.inloe.poc.issuer.facts.DocumentFacts;
import com.inloe.poc.issuer.facts.FactValue;
import java.util.List;

/**
 * 审查主流程编排（P0）：文本块→字段抽取→A类判定→报告文本。
 * 落库由服务层按 issuer_review_run/issuer_rule_result/bid_finding 写入，本类保持纯函数可测。
 */
public final class IssuerReviewOrchestrator {

    public record ReviewOutcome(DocumentFacts facts, List<CheckResult> results, String report) {}

    public ReviewOutcome review(String documentText, String procurementMethod) {
        DocumentFacts facts = new DocumentFactExtractor().extract(documentText);
        facts.put(new FactValue("document_text", documentText, null, null, "text", 1.0, "rule", "原文"));
        if (procurementMethod != null) {
            facts.putMetadata(new FactValue("procurement_method", procurementMethod, null, null, "text", 1.0, "metadata", "经办填报"));
        }
        List<CheckResult> results = RuleEngine.defaultEngine().run(RuleCatalog.checkpoints(), facts);
        return new ReviewOutcome(facts, results, buildReport(results));
    }

    private String buildReport(List<CheckResult> results) {
        long hit = results.stream().filter(r -> r.outcome() == CheckResult.Outcome.HIT).count();
        long pass = results.stream().filter(r -> r.outcome() == CheckResult.Outcome.PASS).count();
        long unjudged = results.stream().filter(r -> r.outcome() == CheckResult.Outcome.UNJUDGED).count();
        StringBuilder sb = new StringBuilder();
        sb.append("招标侧事前审查报告（辅助审查，不替代法定审查）\n");
        sb.append("覆盖判定点 ").append(results.size()).append("：命中 ").append(hit)
          .append("，通过 ").append(pass).append("，未判定 ").append(unjudged).append("\n");
        for (CheckResult r : results) {
            if (r.outcome() == CheckResult.Outcome.HIT) {
                sb.append("- [").append(r.ruleId()).append("] ").append(r.message())
                  .append(" 实测=").append(r.measuredValue()).append(" 阈值=").append(r.thresholdValue())
                  .append(" 证据=").append(r.evidenceQuote()).append("\n");
            }
        }
        return sb.toString();
    }
}
