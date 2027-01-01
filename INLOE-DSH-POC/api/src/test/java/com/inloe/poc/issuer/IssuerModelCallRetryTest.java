package com.inloe.poc.issuer;

import com.inloe.poc.issuer.semantic.DualModelReviewer;
import com.inloe.poc.issuer.semantic.ModelCallMeter;
import com.inloe.poc.issuer.semantic.ModelSemanticJudge;
import com.inloe.poc.issuer.semantic.SemanticFinding;
import com.inloe.poc.issuer.semantic.SemanticJudgeResult;
import com.inloe.poc.issuer.semantic.SemanticModelClient;
import com.inloe.poc.issuer.semantic.SemanticRule;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** B 类拆批重试+调用计量断言（看板 #76），假客户端构造失败场景，不调真实模型。 */
public final class IssuerModelCallRetryTest {
    private static int failures = 0;

    private static void check(String name, boolean ok) {
        System.out.println((ok ? "PASS " : "FAIL ") + name);
        if (!ok) failures++;
    }

    public static void main(String[] args) {
        String segA = "技术要求：须采用指定品牌甲产品，不得替代。";
        String segB = "补充要求：须采用指定品牌乙产品，不得替代。";

        // 1) 整批失败（多片段）→ 拆两半重试成功，判定不丢、计量记 1 败 2 成
        ModelCallMeter meter1 = new ModelCallMeter();
        SemanticModelClient splitClient = prompt -> {
            if (prompt.contains("---片段分隔---")) {
                throw new RuntimeException("read timed out");
            }
            String brand = prompt.contains("品牌甲") ? "须采用指定品牌甲" : "须采用指定品牌乙";
            return "{\"findings\":[{\"ruleCode\":\"1.2.1\",\"evidenceQuote\":\"" + brand
                    + "\",\"reason\":\"疑似指定品牌\",\"confidence\":0.8}]}";
        };
        ModelSemanticJudge judge1 = new ModelSemanticJudge(splitClient, null, meter1);
        SemanticJudgeResult r1 = judge1.judge(SemanticRule.BRAND_MODEL, List.of(segA, segB));
        check("拆批重试恢复判定", r1.status() == SemanticJudgeResult.Status.JUDGED
                && r1.findings().size() == 2);
        ModelCallMeter.Summary s1 = meter1.summary();
        check("计量总3次1败2成", s1.totalCalls() == 3 && s1.failedCalls() == 1
                && s1.successCalls() == 2 && s1.retryCalls() == 2);
        check("无usage明示", !s1.usageReported() && s1.totalTokens() == null
                && meter1.summaryLine().contains("未返回 usage"));

        // 2) 始终失败 → 单条单段原样重试一次后未判定，原因明示尝试次数与最后错误
        ModelCallMeter meter2 = new ModelCallMeter();
        ModelSemanticJudge judge2 = new ModelSemanticJudge(
                prompt -> { throw new RuntimeException("boom-http-500"); }, null, meter2);
        SemanticJudgeResult r2 = judge2.judge(SemanticRule.BRAND_MODEL, List.of(segA));
        check("始终失败记未判定", r2.status() == SemanticJudgeResult.Status.UNJUDGED);
        check("失败原因明示重试次数与错误", r2.message().contains("拆批重试 2 次")
                && r2.message().contains("boom-http-500"));
        check("失败计量2次全败", meter2.summary().totalCalls() == 2
                && meter2.summary().failedCalls() == 2);

        // 3) 端点返回 usage → token 实测计量
        ModelCallMeter meter3 = new ModelCallMeter();
        SemanticModelClient usageClient = new SemanticModelClient() {
            @Override
            public String complete(String prompt) {
                return "{\"findings\":[]}";
            }

            @Override
            public Completion completeWithUsage(String prompt) {
                return new Completion("{\"findings\":[]}", 100, 20, 120);
            }
        };
        new ModelSemanticJudge(usageClient, null, meter3)
                .judge(SemanticRule.BRAND_MODEL, List.of(segA));
        check("usage token计量", meter3.summary().usageReported()
                && meter3.summary().totalTokens() == 120
                && meter3.summaryLine().contains("合计 120"));

        // 4) 复核调用失败重试一次后成功，计量记 review 两条
        ModelCallMeter meter4 = new ModelCallMeter();
        AtomicInteger reviewCalls = new AtomicInteger();
        DualModelReviewer reviewer = new DualModelReviewer(prompt -> {
            if (reviewCalls.incrementAndGet() == 1) {
                throw new RuntimeException("flaky");
            }
            return "{\"reviews\":[{\"index\":0,\"agree\":true,\"confidence\":0.8}]}";
        }, "dual-same-model", meter4);
        SemanticFinding f = new SemanticFinding("1.2.1", "须采用指定品牌甲", "疑似", 0.9, null);
        List<SemanticFinding> reviewed = reviewer.review(SemanticRule.BRAND_MODEL, List.of(f));
        check("复核重试后agree", "agree".equals(reviewed.get(0).reviewVerdict()));
        check("复核计量2次", meter4.summary().totalCalls() == 2
                && meter4.entries().get(0).kind().equals("review"));

        // 5) 上限明示
        check("单批调用上限7", ModelSemanticJudge.MAX_CALLS_PER_BATCH == 7);
        check("拆分深度上限2", ModelSemanticJudge.MAX_SPLIT_DEPTH == 2);

        System.out.println(failures == 0 ? "ALL PASS" : failures + " FAIL");
        if (failures > 0) System.exit(1);
    }
}
