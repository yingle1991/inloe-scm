package com.inloe.poc.issuer;

import com.inloe.poc.issuer.engine.CheckResult;

public class IssuerE2ETest {
    public static void main(String[] args) {
        String doc = "采购公告\n项目预算：100万元。投标保证金：5万元。\n"
            + "公告发布日期：2026年12月1日。投标截止时间：2026年12月10日。\n"
            + "资格要求：投标人须为国有企业，注册资本不低于5000万元。\n"
            + "评分办法：价格分40分，技术分40分，商务分10分。\n";
        var out = new IssuerReviewOrchestrator().review(doc, "招标");
        long hit = out.results().stream().filter(r -> r.outcome() == CheckResult.Outcome.HIT).count();
        System.out.println(out.report());
        if (hit < 3) throw new AssertionError("expected >=3 hits, got " + hit);
        if (!out.report().contains("辅助审查")) throw new AssertionError("report missing disclaimer");
        System.out.println("E2E OK hits=" + hit + " total=" + out.results().size());
    }
}
