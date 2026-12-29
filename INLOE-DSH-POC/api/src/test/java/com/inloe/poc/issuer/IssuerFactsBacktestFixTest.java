package com.inloe.poc.issuer;

import com.inloe.poc.issuer.facts.DocumentFactExtractor;
import com.inloe.poc.issuer.facts.DocumentFacts;
import java.math.BigDecimal;

/**
 * 2026-12-29 真实样本回测三处抽取修复的回归测试（构造文本，非真实样本）：
 * ①总分：价格分「满分60分」冒充总分（原文商务75+技术25=100）；
 * ②付款菜单：付款方式三选一评分档位（65%/60%/90%）被当实际验收款条款；
 * ③相邻串位：验收款90%/质保金10% 抽成验收款10%。
 * 无 JUnit 依赖的 main harness，断言失败退出码非 0。
 */
public final class IssuerFactsBacktestFixTest {

    private static int failures = 0;
    private static int assertions = 0;

    public static void main(String[] args) {
        DocumentFactExtractor extractor = new DocumentFactExtractor();

        // ---------- ① 总分：分部合计 / 满分不冒充 ----------
        // S1 型：商务75+技术25=100，价格分基准价满分60是子项
        DocumentFacts s1 = extractor.extract(
                "评标办法：商务部分75分，技术部分25分。价格分以基准价为满分60分计算。");
        print("S1型 商务75+技术25，价格满分60", s1);
        checkNum("S1 scoreTotal=100（分部合计）", s1.scoreTotal().orElse(null), "100");
        checkNum("S1 商务分大项", s1.scoreItems().get("商务分"), "75");
        checkNum("S1 技术分大项", s1.scoreItems().get("技术分"), "25");
        check("S1 价格分子项不落大项（防重复计）", !s1.scoreItems().containsKey("价格分"));
        check("S1 大项合计=100", sumItems(s1).compareTo(new BigDecimal("100")) == 0);

        // S4 型：商务60+技术40=100，价格满分40
        DocumentFacts s4 = extractor.extract(
                "商务部分60分，技术部分40分。价格分满分40分。");
        checkNum("S4 scoreTotal=100", s4.scoreTotal().orElse(null), "100");
        check("S4 价格分不落大项", !s4.scoreItems().containsKey("价格分"));

        // 只有分项满分：总分不填（记未判定），不许冒充
        DocumentFacts onlyFull = extractor.extract("价格分以基准价为满分60分计算。");
        check("只有满分60 scoreTotal不填", onlyFull.scoreTotal().isEmpty());
        checkNum("只有满分60 价格分大项仍抽", onlyFull.scoreItems().get("价格分"), "60");

        DocumentFacts bareFull = extractor.extract(
                "满分100分，价格分30分，技术分50分，商务分20分。");
        check("裸满分100不作总分", bareFull.scoreTotal().isEmpty());
        check("裸满分100 大项仍抽齐", bareFull.scoreItems().size() == 3);

        DocumentFacts priceScoringFull = extractor.extract("价格评分满分60分，技术分40分。");
        check("价格评分满分60不作总分", priceScoringFull.scoreTotal().isEmpty());

        // 分部总分表述：商务部分总分75不是评标总分
        DocumentFacts sectionTotals = extractor.extract(
                "商务部分总分75分，技术部分总分25分。");
        checkNum("分部总分表述 scoreTotal=100", sectionTotals.scoreTotal().orElse(null), "100");

        // 综合评分满分是总分语境
        DocumentFacts comprehensive = extractor.extract(
                "综合评分满分100分，价格分满分60分。");
        checkNum("综合评分满分 scoreTotal=100", comprehensive.scoreTotal().orElse(null), "100");

        DocumentFacts scoringFull = extractor.extract("评标办法：评分满分100分，价格分30分。");
        checkNum("评分满分 scoreTotal=100", scoringFull.scoreTotal().orElse(null), "100");

        // 裸分部同句（无其他评分项）
        DocumentFacts bareSections = extractor.extract("商务75分，技术25分。");
        checkNum("裸分部 scoreTotal=100", bareSections.scoreTotal().orElse(null), "100");

        // 三项清单不是商务+技术分部：不合计冒充总分（大项合计由算术规则校验）
        DocumentFacts threeItems = extractor.extract("商务分20分，技术分50分，价格分30分。");
        check("三项清单 scoreTotal不填", threeItems.scoreTotal().isEmpty());
        check("三项清单 大项=3", threeItems.scoreItems().size() == 3);

        // 分部括号注释可认；裸提子项分不绑分部
        DocumentFacts parenthetical = extractor.extract(
                "商务部分（含价格分）75分，技术部分25分。");
        checkNum("分部括号注释 scoreTotal=100", parenthetical.scoreTotal().orElse(null), "100");

        DocumentFacts subitemOnly = extractor.extract("商务部分中价格分60分，技术部分25分。");
        check("只提子项分 scoreTotal不填", subitemOnly.scoreTotal().isEmpty());

        // 显式总分与分部合计不一致：保留原文总分，不用合计掩盖
        DocumentFacts conflict = extractor.extract(
                "评标总分110分。商务部分75分，技术部分25分。");
        checkNum("总分冲突保留显式110", conflict.scoreTotal().orElse(null), "110");
        checkNum("总分冲突 商务分大项", conflict.scoreItems().get("商务分"), "75");

        // 表格里只有价格分子项、正文才有分部：表格遍不得先锁子项
        DocumentFacts tablePrice = extractor.extract("""
                投标人须知前附表
                | 价格分 | 60分 |
                第三章 评标办法
                商务部分75分，技术部分25分。
                """);
        checkNum("表格子项+正文分部 scoreTotal=100", tablePrice.scoreTotal().orElse(null), "100");
        check("表格子项+正文分部 价格分不落大项", !tablePrice.scoreItems().containsKey("价格分"));

        // ---------- ① 回归：原有正常总分场景 ----------
        DocumentFacts normalTotal = extractor.extract(
                "本项目采用综合评分法，评标总分100分。其中价格分30分，技术分50分，商务分20分。");
        checkNum("回归 评标总分100", normalTotal.scoreTotal().orElse(null), "100");
        check("回归 大项=3", normalTotal.scoreItems().size() == 3);

        DocumentFacts overTotal = extractor.extract(
                "评分总分110分，价格分40分，技术分50分，商务分20分。");
        checkNum("回归 总分110照抽（违规可检）", overTotal.scoreTotal().orElse(null), "110");

        DocumentFacts hundred = extractor.extract(
                "评标办法采用百分制，价格分40分，技术分40分，商务分20分。");
        checkNum("回归 百分制推断100", hundred.scoreTotal().orElse(null), "100");

        DocumentFacts tableTotal = extractor.extract("""
                投标人须知前附表
                | 评标总分 | 100分 |
                第三章 评标办法
                评标总分90分。
                """);
        checkNum("回归 前附表总分优先", tableTotal.scoreTotal().orElse(null), "100");
        checkConf("回归 前附表总分conf=0.95", tableTotal, DocumentFacts.SCORE_TOTAL, 0.95);

        // ---------- ② 付款菜单：选项档位整段跳过 ----------
        // S4 型：三选一评分菜单，65%不是实际验收款
        DocumentFacts menu = extractor.extract(
                "付款方式评分：投标人选择其一，验收款65%得10分，验收款60%得8分，验收款90%得5分。");
        print("S4型 付款三选一菜单", menu);
        check("菜单 验收款不抽", !menu.paymentRatios().containsKey("验收款"));
        check("菜单 无任何付款比例", menu.paymentRatios().isEmpty());
        check("菜单 契约字段不填", menu.get(DocumentFacts.POST_ACCEPTANCE_PAYMENT_RATIO).isEmpty());

        // 菜单无节点名词重复、只有泛称支付：泛称也不许捡菜单档位
        DocumentFacts menuGeneric = extractor.extract(
                "付款方式三选一：验收后支付合同价款的65%得10分，支付60%得8分，支付90%得5分。");
        check("菜单泛称 无付款比例", menuGeneric.paymentRatios().isEmpty());

        // 菜单头评分+分别对应得分，档位句内无得X分
        DocumentFacts menuHeader = extractor.extract(
                "付款方式评分（选择其一）：验收款65%，验收款60%，验收款90%，分别对应10分、8分、5分。");
        check("菜单头评分 无付款比例", menuHeader.paymentRatios().isEmpty());

        // 菜单之后有真实条款：只抽真实条款
        DocumentFacts menuThenReal = extractor.extract(
                "付款方式评分：投标人选择其一，验收款65%得10分，验收款60%得8分。"
                        + "合同付款条款：预付款30%，验收款70%。");
        checkNum("菜单后真实 预付款", menuThenReal.paymentRatios().get("预付款"), "0.30");
        checkNum("菜单后真实 验收款=70%非菜单档", menuThenReal.paymentRatios().get("验收款"), "0.70");

        // 真实条款在前、菜单在后：菜单不覆盖
        DocumentFacts realThenMenu = extractor.extract(
                "合同付款：验收款90%，质保金10%。"
                        + "付款方式评分选择其一：验收款65%得10分。");
        checkNum("真实在前 验收款=90%", realThenMenu.paymentRatios().get("验收款"), "0.90");
        checkNum("真实在前 质保金=10%", realThenMenu.paymentRatios().get("质保金"), "0.10");

        // 前附表真实条款 + 正文菜单：菜单标记不在表格行，表格遍跳过、正文遍抽真实值
        DocumentFacts tableRealMenu = extractor.extract("""
                投标人须知前附表
                | 验收款 | 80% |
                | 质保金 | 10% |
                第三章 评标办法
                付款方式评分选择其一：验收款65%得10分，验收款60%得8分。
                """);
        checkNum("前附表真实+正文菜单 验收款=80%", tableRealMenu.paymentRatios().get("验收款"), "0.80");
        checkNum("前附表真实+正文菜单 质保金=10%", tableRealMenu.paymentRatios().get("质保金"), "0.10");

        // ---------- ③ 相邻串位：紧邻绑定 / 分别配对 / 反向绑定 ----------
        // S3 型原文序：验收90、质保10
        DocumentFacts adjacent = extractor.extract("验收款90%，质保金10%。");
        print("S3型 验收款90% 质保金10%", adjacent);
        checkNum("相邻 验收款=90%", adjacent.paymentRatios().get("验收款"), "0.90");
        checkNum("相邻 质保金=10%", adjacent.paymentRatios().get("质保金"), "0.10");
        checkNum("相邻 契约验收款", adjacent.num(DocumentFacts.POST_ACCEPTANCE_PAYMENT_RATIO).orElse(null), "0.90");
        checkNum("相邻 契约质保金", adjacent.num(DocumentFacts.RETENTION_PAYMENT_RATIO).orElse(null), "0.10");

        // 分别配对逆序：旧逻辑把验收款绑成第一个比例10%
        DocumentFacts respectivelyReverse = extractor.extract("质保金与验收款比例分别为10%和90%。");
        checkNum("分别逆序 质保金=10%", respectivelyReverse.paymentRatios().get("质保金"), "0.10");
        checkNum("分别逆序 验收款=90%非10%", respectivelyReverse.paymentRatios().get("验收款"), "0.90");

        DocumentFacts respectivelyForward = extractor.extract("验收款、质保金分别占90%、10%。");
        checkNum("分别正序 验收款=90%", respectivelyForward.paymentRatios().get("验收款"), "0.90");
        checkNum("分别正序 质保金=10%", respectivelyForward.paymentRatios().get("质保金"), "0.10");

        DocumentFacts respectivelyThree = extractor.extract(
                "预付款、验收款与质保金比例分别为30%、60%与10%。");
        checkNum("分别三项 预付款", respectivelyThree.paymentRatios().get("预付款"), "0.30");
        checkNum("分别三项 验收款", respectivelyThree.paymentRatios().get("验收款"), "0.60");
        checkNum("分别三项 质保金", respectivelyThree.paymentRatios().get("质保金"), "0.10");

        DocumentFacts respectivelyCn = extractor.extract(
                "验收款与质保金比例分别为百分之九十和百分之十。");
        checkNum("分别中文 验收款=90%", respectivelyCn.paymentRatios().get("验收款"), "0.90");
        checkNum("分别中文 质保金=10%", respectivelyCn.paymentRatios().get("质保金"), "0.10");

        // 分别数量对不上：不猜
        DocumentFacts respectivelyMismatch = extractor.extract("质保金与验收款比例分别为10%。");
        check("分别数量不符 不抽", respectivelyMismatch.paymentRatios().isEmpty());

        // 间隔含其他节点：验收款（质保金除外）…质保金10%，验收款90%
        DocumentFacts intervening = extractor.extract(
                "验收款（质保金除外）按合同约定支付，质保金10%，验收款90%。");
        checkNum("间隔含节点 验收款=90%非10%", intervening.paymentRatios().get("验收款"), "0.90");
        checkNum("间隔含节点 质保金=10%", intervening.paymentRatios().get("质保金"), "0.10");

        // 反向绑定：90%为验收款，剩余10%为质保金
        DocumentFacts reverse = extractor.extract(
                "验收合格后支付合同价款的90%为验收款，剩余10%为质保金。");
        checkNum("反向 验收款=90%", reverse.paymentRatios().get("验收款"), "0.90");
        checkNum("反向 质保金=10%", reverse.paymentRatios().get("质保金"), "0.10");

        // 扣除语境：被扣的10%是质保金，90%无节点绑定不猜验收款
        DocumentFacts deduction = extractor.extract("验收款扣除质保金10%后支付90%。");
        checkNum("扣除 质保金=10%", deduction.paymentRatios().get("质保金"), "0.10");
        check("扣除 验收款不猜", !deduction.paymentRatios().containsKey("验收款"));

        // 质保金预留表述仍认
        DocumentFacts retentionReserve = extractor.extract("质保金预留比例为10%，验收款90%。");
        checkNum("质保金预留=10%", retentionReserve.paymentRatios().get("质保金"), "0.10");
        checkNum("质保金预留 验收款=90%", retentionReserve.paymentRatios().get("验收款"), "0.90");

        // ---------- ②③ 回归：原有正常付款场景 ----------
        DocumentFacts normalPayment = extractor.extract("付款方式：预付款30%，验收款60%，质保金10%。");
        checkNum("回归 预付款30%", normalPayment.paymentRatios().get("预付款"), "0.30");
        checkNum("回归 验收款60%", normalPayment.paymentRatios().get("验收款"), "0.60");
        checkNum("回归 质保金10%", normalPayment.paymentRatios().get("质保金"), "0.10");
        checkNum("回归 契约预付款", normalPayment.num(DocumentFacts.PREPAYMENT_RATIO).orElse(null), "0.30");

        DocumentFacts cnPayment = extractor.extract("预付款为合同价款的百分之三十，质保金为百分之五。");
        checkNum("回归 预付款百分之三十", cnPayment.paymentRatios().get("预付款"), "0.30");
        checkNum("回归 质保金百分之五", cnPayment.paymentRatios().get("质保金"), "0.05");

        DocumentFacts longGap = extractor.extract("验收款在验收合格后支付至合同总价款的90%，质保金为合同价款的10%。");
        checkNum("回归 长间隔验收款90%", longGap.paymentRatios().get("验收款"), "0.90");
        checkNum("回归 长间隔质保金10%", longGap.paymentRatios().get("质保金"), "0.10");

        DocumentFacts generic = extractor.extract("付款比例为30%。");
        checkNum("回归 泛称付款比例", generic.paymentRatios().get("付款"), "0.30");

        DocumentFacts tablePayment = extractor.extract("""
                投标人须知前附表
                | 验收款 | 80% |
                第三章 合同条款
                验收款70%。
                """);
        checkNum("回归 前附表付款优先", tablePayment.paymentRatios().get("验收款"), "0.80");
        checkConf("回归 前附表付款conf=0.95", tablePayment,
                DocumentFacts.PAYMENT_RATIO_PREFIX + "验收款", 0.95);

        // ---------- 变体防串位 ----------
        DocumentFacts sectionRespectively = extractor.extract(
                "商务部分和技术部分分别为75分和25分。");
        checkNum("分部分别配对 scoreTotal=100",
                sectionRespectively.scoreTotal().orElse(null), "100");

        DocumentFacts respectivelyColon = extractor.extract(
                "验收款、质保金比例分别为：90%、10%。");
        checkNum("分别带冒号 验收款=90%", respectivelyColon.paymentRatios().get("验收款"), "0.90");
        checkNum("分别带冒号 质保金=10%", respectivelyColon.paymentRatios().get("质保金"), "0.10");

        // 节点清单无「分别」：第一个比例归属不明，不串绑给清单末位节点
        DocumentFacts listNoRespectively = extractor.extract("验收款和质保金的比例是90%和10%。");
        check("清单无分别 不串绑", listNoRespectively.paymentRatios().isEmpty());

        DocumentFacts listBare = extractor.extract("验收款、质保金90%、10%。");
        check("清单裸比例 不串绑", listBare.paymentRatios().isEmpty());

        DocumentFacts scoreList = extractor.extract("价格分和技术分是30分和50分。");
        check("评分清单无分别 不串绑大项", scoreList.scoreItems().isEmpty());
        check("评分清单无分别 总分不填", scoreList.scoreTotal().isEmpty());

        DocumentFacts menuChoosePayment = extractor.extract(
                "请选择付款方式：验收款65%，验收款90%。");
        check("选择付款方式菜单 不抽", menuChoosePayment.paymentRatios().isEmpty());

        DocumentFacts menuParenScore = extractor.extract(
                "付款条件：验收款65%（10分），验收款90%（5分）。");
        check("比例后括号得分菜单 不抽", menuParenScore.paymentRatios().isEmpty());

        check("空文本无事实", extractor.extract("本文件无关键字段。").all().isEmpty());

        if (failures > 0) {
            System.out.println("BACKTEST-FIX FAILED: " + failures + "/" + assertions + " 项断言失败");
            System.exit(1);
        }
        System.out.println("BACKTEST-FIX OK: " + assertions + " 项断言全部通过");
    }

    private static BigDecimal sumItems(DocumentFacts facts) {
        return facts.scoreItems().values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static void print(String title, DocumentFacts facts) {
        System.out.println("== " + title + " ==");
        facts.all().values().stream()
                .sorted((x, y) -> x.fieldName().compareTo(y.fieldName()))
                .forEach(f -> System.out.printf("  %-28s %-14s conf=%.2f %s%n",
                        f.fieldName(), f.valueText(), f.confidence(), f.evidenceQuote()));
        System.out.println();
    }

    private static void check(String name, boolean ok) {
        assertions++;
        if (!ok) {
            failures++;
            System.out.println("FAIL " + name);
        }
    }

    private static void checkNum(String name, BigDecimal actual, String expected) {
        assertions++;
        boolean ok = actual != null && actual.compareTo(new BigDecimal(expected)) == 0;
        if (!ok) {
            failures++;
            System.out.println("FAIL " + name + " expected=" + expected + " actual=" + actual);
        }
    }

    private static void checkConf(String name, DocumentFacts facts, String field, double expected) {
        assertions++;
        double actual = facts.get(field).map(v -> v.confidence()).orElse(-1.0);
        if (Math.abs(actual - expected) > 1e-9) {
            failures++;
            System.out.println("FAIL " + name + " expected=" + expected + " actual=" + actual);
        }
    }
}
