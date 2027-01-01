package com.inloe.poc.issuer;

import com.inloe.poc.issuer.engine.CheckResult;
import com.inloe.poc.issuer.engine.RuleCatalog;
import com.inloe.poc.issuer.engine.RuleCatalog.DocumentType;
import com.inloe.poc.issuer.engine.RuleEngine;
import com.inloe.poc.issuer.facts.DocumentFactExtractor;
import com.inloe.poc.issuer.facts.DocumentFacts;
import com.inloe.poc.issuer.facts.FactValue;
import java.util.List;

/**
 * 审查主流程编排（P0）：文本块→字段抽取→A类判定→文件类型分流→报告文本。
 * 落库由服务层按 issuer_review_run/issuer_rule_result/bid_finding 写入，本类保持纯函数可测。
 * 文件类型缺省 TENDER（完整采购文件全量审查），兼容旧调用。
 */
public final class IssuerReviewOrchestrator {

    public record ReviewOutcome(DocumentFacts facts, List<CheckResult> results, String report,
            DocumentType documentType, List<String> notices) {
    }

    public ReviewOutcome review(String documentText, String procurementMethod) {
        return review(documentText, procurementMethod, DocumentType.TENDER);
    }

    public ReviewOutcome review(String documentText, String procurementMethod,
            DocumentType documentType) {
        DocumentType type = documentType == null ? DocumentType.TENDER : documentType;
        DocumentFacts facts = new DocumentFactExtractor().extract(documentText);
        facts.put(new FactValue("document_text", documentText, null, null, "text", 1.0, "rule", "原文"));
        facts.putMetadata(new FactValue("document_type", type.name(), null, null,
                "text", 1.0, "metadata", "经办填报文件类型"));
        if (procurementMethod != null) {
            facts.putMetadata(new FactValue("procurement_method", procurementMethod, null, null,
                    "text", 1.0, "metadata", "经办填报"));
        }
        List<CheckResult> results = new java.util.ArrayList<>(RuleCatalog.applyDocumentType(
                RuleEngine.defaultEngine().run(RuleCatalog.checkpoints(), facts), type));
        results.addAll(com.inloe.poc.issuer.semantic.SemanticJudges.judgeText(documentText));
        List<String> notices = RuleCatalog.keyDateNotices(facts, type);
        return new ReviewOutcome(facts, results, buildReport(results, type, notices), type, notices);
    }

    private String buildReport(List<CheckResult> results, DocumentType type, List<String> notices) {
        long hit = results.stream().filter(r -> r.outcome() == CheckResult.Outcome.HIT).count();
        long pass = results.stream().filter(r -> r.outcome() == CheckResult.Outcome.PASS).count();
        long na = results.stream().filter(r -> r.outcome() == CheckResult.Outcome.NA).count();
        long unjudged = results.stream().filter(r -> r.outcome() == CheckResult.Outcome.UNJUDGED).count();
        StringBuilder sb = new StringBuilder();
        sb.append("招标侧事前审查报告（辅助审查，不替代法定审查）\n");
        sb.append("文件类型：").append(type.label()).append("（").append(type.name()).append("）");
        if (type != DocumentType.TENDER) {
            sb.append("，非完整采购文件：不适用的完整性要素记不适用，其余完整性命中降为提示级");
        }
        sb.append("\n");
        sb.append("覆盖判定点 ").append(results.size()).append("：命中 ").append(hit)
          .append("，通过 ").append(pass).append("，不适用 ").append(na)
          .append("，未判定 ").append(unjudged).append("\n");
        for (String notice : notices) {
            sb.append(notice).append("\n");
        }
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
