package com.inloe.poc.issuer;

import com.inloe.poc.issuer.semantic.DualModelReviewer;
import com.inloe.poc.issuer.semantic.SemanticFinding;
import com.inloe.poc.issuer.semantic.SemanticRule;
import java.util.List;

/** 双模型复核+分级置信挂钩+7+1分层断言（看板 #60），假客户端不付费。 */
public final class IssuerDualReviewTest {
    private static int failures = 0;
    private static void check(String name, boolean ok) {
        System.out.println((ok ? "PASS " : "FAIL ") + name);
        if (!ok) failures++;
    }
    public static void main(String[] args) {
        SemanticFinding f = new SemanticFinding("1.2.1", "须采用指定品牌", "疑似指定", 0.9, null);
        DualModelReviewer agree = new DualModelReviewer(
                p -> "{\"reviews\":[{\"index\":0,\"agree\":true,\"confidence\":0.8}]}", "dual");
        List<SemanticFinding> a = agree.review(SemanticRule.BRAND_MODEL, List.of(f));
        check("复核一致标agree", "agree".equals(a.get(0).reviewVerdict()));
        check("一致置信不降", a.get(0).confidence() >= 0.85);
        DualModelReviewer disagree = new DualModelReviewer(
                p -> "{\"reviews\":[{\"index\":0,\"agree\":false,\"confidence\":0.6}]}", "dual");
        List<SemanticFinding> d = disagree.review(SemanticRule.BRAND_MODEL, List.of(f));
        check("复核不一致标disagree", "disagree".equals(d.get(0).reviewVerdict()));
        check("不一致置信大降", d.get(0).confidence() <= 0.3);
        DualModelReviewer broken = new DualModelReviewer(p -> { throw new RuntimeException("x"); }, "dual");
        check("复核失败降级", "review_failed".equals(
                broken.review(SemanticRule.BRAND_MODEL, List.of(f)).get(0).reviewVerdict()));
        check("置信0.3致命封顶提示", "advice".equals(IssuerReviewService.capByConfidence("fatal", 0.3)));
        check("置信0.5致命封顶一般", "general".equals(IssuerReviewService.capByConfidence("fatal", 0.5)));
        check("置信0.7致命封顶严重", "serious".equals(IssuerReviewService.capByConfidence("fatal", 0.7)));
        check("置信0.9致命不封", "fatal".equals(IssuerReviewService.capByConfidence("fatal", 0.9)));
        check("公平竞争归ODRL层", "6".equals(OntologyLayers.layerOf("5.1", "第五部分", "公平", "A")));
        check("B类归OWL层", "2".equals(OntologyLayers.layerOf("1.2.1", "第一部分", "需求", "B")));
        check("C类归SPARQL层", "7".equals(OntologyLayers.layerOf("3.1", "第三部分", "信用", "C")));
        check("完整性归RDF层", "1".equals(OntologyLayers.layerOf("2.1", "第二部分 完整性审核", "文件", "A")));
        System.out.println(failures == 0 ? "ALL PASS" : failures + " FAIL");
        if (failures > 0) System.exit(1);
    }
}
