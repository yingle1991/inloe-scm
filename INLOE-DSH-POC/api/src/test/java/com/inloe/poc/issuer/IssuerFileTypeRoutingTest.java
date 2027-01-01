package com.inloe.poc.issuer;

import com.inloe.poc.issuer.engine.CheckResult;
import com.inloe.poc.issuer.engine.CheckResult.Certainty;
import com.inloe.poc.issuer.engine.CheckResult.Outcome;
import com.inloe.poc.issuer.engine.FieldNames;
import com.inloe.poc.issuer.engine.RuleCatalog;
import com.inloe.poc.issuer.engine.RuleCatalog.DocumentType;
import com.inloe.poc.issuer.engine.RuleCheckpoint;
import com.inloe.poc.issuer.engine.RuleEngine;
import com.inloe.poc.issuer.facts.DocumentFacts;
import com.inloe.poc.issuer.facts.FactValue;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 文件类型分流 + 同义词扩充 + 绿色节能去重 + 关键日期提示 + 会签改口径测试
 * （2026-12-29 真实样本回测调整建议 2/3/5/6）。
 * 无 JUnit 依赖的 main harness，断言失败退出码非 0。
 */
public final class IssuerFileTypeRoutingTest {

    private static int failures = 0;
    private static int assertions = 0;

    public static void main(String[] args) {
        typeParsing();
        routingPerType();
        synonyms();
        greenDedupe();
        keyDateNotices();
        orchestratorCompat();
        System.out.printf("断言 %d 项，失败 %d 项%n", assertions, failures);
        if (failures > 0) {
            System.out.println("FILE TYPE ROUTING TEST FAILED");
            System.exit(1);
        }
        System.out.println("FILE TYPE ROUTING TEST OK");
    }

    private static void typeParsing() {
        check("null默认TENDER", DocumentType.fromString(null) == DocumentType.TENDER);
        check("空默认TENDER", DocumentType.fromString(" ") == DocumentType.TENDER);
        check("未知默认TENDER", DocumentType.fromString("whatever") == DocumentType.TENDER);
        check("枚举名", DocumentType.fromString("INQUIRY") == DocumentType.INQUIRY);
        check("小写枚举名", DocumentType.fromString("disposal") == DocumentType.DISPOSAL);
        check("中文名", DocumentType.fromString("需求附件") == DocumentType.REQUIREMENT_ATTACHMENT);
        check("中文别名询价公告", DocumentType.fromString("询价公告文件") == DocumentType.INQUIRY);
    }

    /** 同一份稀疏文本，四种文件类型挂的完整性规则集应明显不同。 */
    private static void routingPerType() {
        String sparse = "本文件内容如下，请仔细阅读。";
        Map<String, CheckResult> tender = byCheckpoint(routed(sparse, DocumentType.TENDER));
        Map<String, CheckResult> inquiry = byCheckpoint(routed(sparse, DocumentType.INQUIRY));
        Map<String, CheckResult> attachment = byCheckpoint(
                routed(sparse, DocumentType.REQUIREMENT_ATTACHMENT));
        Map<String, CheckResult> disposal = byCheckpoint(routed(sparse, DocumentType.DISPOSAL));

        // TENDER：完整性全跑，致命项疑似命中；仅绿色去重产生 1 条 NA
        check("TENDER评标办法HIT/SUSPECT", is(tender, "2.5#1", Outcome.HIT, Certainty.SUSPECT));
        check("TENDER最高限价HIT/SUSPECT", is(tender, "2.16#1", Outcome.HIT, Certainty.SUSPECT));
        check("TENDER仅2.15方式不适用+绿色去重+会签轨迹3条NA", countOutcome(tender, Outcome.NA) == 3);
        // 会签改口径（#75）：流程轨迹核对不在正文，记NA不落命中
        check("TENDER会签NA", tender.get("2.10#1").outcome() == Outcome.NA);
        check("会签明示轨迹核对", tender.get("2.10#1").message().contains("轨迹核对")
                && tender.get("2.10#1").message().contains("不报文件要素缺失"));
        check("会签目录等级suggestion", RuleCatalog.checkpoints().stream()
                .filter(cp -> cp.checkpointId().equals("2.10#1"))
                .allMatch(cp -> "suggestion".equals(cp.riskLevel())));

        // INQUIRY：须知/资格格式/评标办法/合同/格式/会签/方式说明 NA 并明示原因
        for (String cp : List.of("2.2#1", "2.3#1", "2.5#1", "2.6#1", "2.7#1", "2.10#1", "2.15#1")) {
            check("INQUIRY " + cp + " NA", inquiry.get(cp).outcome() == Outcome.NA
                    && inquiry.get(cp).message().contains("询价公告")
                    && inquiry.get(cp).message().contains("不适用"));
        }
        // 其余完整性命中降提示级，不再疑似/致命口径
        check("INQUIRY最高限价HIT/WARNING", is(inquiry, "2.16#1", Outcome.HIT, Certainty.WARNING));
        check("INQUIRY需求描述HIT/WARNING", is(inquiry, "2.4#1", Outcome.HIT, Certainty.WARNING));
        check("INQUIRY完整性命中全WARNING", completenessHits(inquiry).stream()
                .allMatch(r -> r.certainty() == Certainty.WARNING));

        // REQUIREMENT_ATTACHMENT：只留需求相关完整性项
        check("附件采购公告NA", attachment.get("2.1#1").outcome() == Outcome.NA);
        check("附件最高限价NA", attachment.get("2.16#1").outcome() == Outcome.NA);
        check("附件合同NA", attachment.get("2.6#1").outcome() == Outcome.NA);
        check("附件需求描述HIT/WARNING", is(attachment, "2.4#1", Outcome.HIT, Certainty.WARNING));
        long completenessTotal = RuleCatalog.checkpoints().stream()
                .filter(cp -> cp.executorType() == RuleCheckpoint.ExecutorType.COMPLETENESS).count();
        check("附件NA=完整性总数-保留4", countOutcome(attachment, Outcome.NA) == completenessTotal - 4);

        // DISPOSAL：最高限价/绿色节能不适用，报价/无效情形保留为提示
        check("处置最高限价NA", disposal.get("2.16#1").outcome() == Outcome.NA);
        check("处置绿色1.2.7 NA", disposal.get("1.2.7#1").outcome() == Outcome.NA);
        check("处置绿色2.18 NA", disposal.get("2.18#1").outcome() == Outcome.NA);
        check("处置报价要求HIT/WARNING", is(disposal, "2.8#1", Outcome.HIT, Certainty.WARNING));
        check("处置无效情形HIT/WARNING", is(disposal, "2.14#1", Outcome.HIT, Certainty.WARNING));

        // 四种类型 NA 规模递增/互不相同，规则集确实分流
        check("NA规模TENDER<INQUIRY<DISPOSAL<附件",
                countOutcome(tender, Outcome.NA) < countOutcome(inquiry, Outcome.NA)
                        && countOutcome(inquiry, Outcome.NA) < countOutcome(disposal, Outcome.NA)
                        && countOutcome(disposal, Outcome.NA) < countOutcome(attachment, Outcome.NA));
        // 非完整性规则不分流：排斥联合体在询价公告里照样报
        Map<String, CheckResult> inquiryJoint = byCheckpoint(
                routed("本项目不接受联合体投标。", DocumentType.INQUIRY));
        check("INQUIRY排斥联合体仍HIT", inquiryJoint.get("1.1.5#1").outcome() == Outcome.HIT);
    }

    /** 回测四条同义词误报的说法现在应判要素存在。 */
    private static void synonyms() {
        check("合同章节变体-条款及格式", pass("2.6#1", "第五章 合同条款及格式\n本合同约定如下。"));
        check("合同章节变体-草案", pass("2.6#1", "合同草案见附件，中标后签订。"));
        check("合同章节变体-签订合同", pass("2.6#1", "中标人应在通知发出后签订合同。"));
        check("无效动词式-将被否决", pass("2.14#1", "未按要求密封的投标将被否决。"));
        check("无效动词式-作废标处理", pass("2.14#1", "逾期送达的作废标处理。"));
        check("无效动词式-投标无效", pass("2.14#1", "串通投标的，投标无效。"));
        check("异议-招标文件异议", pass("2.11#1", "投标人可对招标文件异议提出书面说明。"));
        check("异议-开标异议", pass("2.11#1", "开标异议应当场提出。"));
        check("报价章节式-投标报价", pass("2.8#1", "投标报价章节：报价应含税。"));
        check("报价章节式-分项报价", pass("2.8#1", "分项报价清单见附件。"));
        check("公告-询价公告", pass("2.1#1", "询价公告如下，欢迎报价。"));
        check("需求-处置标的", pass("2.4#1", "处置标的清单见附件。"));
    }

    private static void greenDedupe() {
        Map<String, CheckResult> both = byCheckpoint(
                routed("本文件内容如下，请仔细阅读。", DocumentType.TENDER));
        long greenHits = List.of("1.2.7#1", "2.18#1").stream()
                .filter(cp -> both.get(cp).outcome() == Outcome.HIT).count();
        check("绿色双报只报一条", greenHits == 1 && both.get("2.18#1").outcome() == Outcome.HIT);
        check("绿色1.2.7合并NA明示", both.get("1.2.7#1").outcome() == Outcome.NA
                && both.get("1.2.7#1").message().contains("合并去重"));
        // 仅一条命中（2.18 要素存在、1.2.7 缺失）不去重，保留真实命中
        Map<String, CheckResult> single = byCheckpoint(
                routed("优先选用节能产品。", DocumentType.TENDER));
        check("绿色单命中不去重", single.get("1.2.7#1").outcome() == Outcome.HIT
                && single.get("2.18#1").outcome() == Outcome.PASS);
    }

    private static void keyDateNotices() {
        DocumentFacts noDates = facts("投标截止时间以平台公告为准，开标时间另行通知。");
        List<String> notices = RuleCatalog.keyDateNotices(noDates, DocumentType.TENDER);
        check("关键日期缺失单列2条", notices.size() == 2
                && notices.stream().allMatch(n -> n.contains("【关键日期提示】")
                        && n.contains("平台公告")));
        DocumentFacts withDates = facts("投标截止与开标同日进行。");
        withDates.put(FactValue.date(DocumentFacts.BID_DEADLINE, LocalDate.of(2026, 12, 10),
                0.9, "rule", "截止"));
        withDates.put(FactValue.date(DocumentFacts.OPEN_BID_DATE, LocalDate.of(2026, 12, 10),
                0.9, "rule", "开标"));
        check("关键日期齐全无提示",
                RuleCatalog.keyDateNotices(withDates, DocumentType.TENDER).isEmpty());
        List<String> attachment = RuleCatalog.keyDateNotices(noDates,
                DocumentType.REQUIREMENT_ATTACHMENT);
        check("附件日期只明示口径", attachment.size() == 1
                && attachment.get(0).contains("不承载"));
    }

    private static void orchestratorCompat() {
        IssuerReviewOrchestrator orchestrator = new IssuerReviewOrchestrator();
        var legacy = orchestrator.review("采购公告\n投标截止时间以平台公告为准。", "招标");
        check("旧调用默认TENDER", legacy.documentType() == DocumentType.TENDER);
        check("报告单列关键日期提示", legacy.report().contains("【关键日期提示】")
                && !legacy.notices().isEmpty());
        check("判定点总数=A类目录+B类27条", legacy.results().size() == RuleCatalog.checkpoints().size() + 27);
        var inquiry = orchestrator.review("询价公告\n请按需求报价。", "询价", DocumentType.INQUIRY);
        check("询价报告明示类型与不适用", inquiry.report().contains("文件类型：询价公告")
                && inquiry.report().contains("不适用"));
        check("询价评标办法NA", byCheckpoint(inquiry.results()).get("2.5#1").outcome() == Outcome.NA);
    }

    // ---------- 辅助 ----------

    private static List<CheckResult> routed(String text, DocumentType type) {
        return RuleCatalog.applyDocumentType(
                RuleEngine.defaultEngine().run(RuleCatalog.checkpoints(), facts(text)), type);
    }

    private static boolean pass(String checkpointId, String text) {
        RuleCheckpoint cp = RuleCatalog.checkpoints().stream()
                .filter(c -> c.checkpointId().equals(checkpointId)).findFirst().orElseThrow();
        return RuleEngine.defaultEngine().run(List.of(cp), facts(text)).get(0).outcome() == Outcome.PASS;
    }

    private static DocumentFacts facts(String text) {
        DocumentFacts facts = new DocumentFacts();
        facts.put(new FactValue(FieldNames.DOCUMENT_TEXT, text, null, null, "text", 0.9, "rule", text));
        facts.put(new FactValue(FieldNames.PROCUREMENT_METHOD, "公开招标", null, null,
                "text", 0.9, "metadata", "测试"));
        return facts;
    }

    private static Map<String, CheckResult> byCheckpoint(List<CheckResult> results) {
        return results.stream().collect(Collectors.toMap(CheckResult::checkpointId, Function.identity()));
    }

    private static boolean is(Map<String, CheckResult> results, String checkpointId,
            Outcome outcome, Certainty certainty) {
        CheckResult r = results.get(checkpointId);
        return r != null && r.outcome() == outcome && r.certainty() == certainty;
    }

    private static long countOutcome(Map<String, CheckResult> results, Outcome outcome) {
        return results.values().stream().filter(r -> r.outcome() == outcome).count();
    }

    private static List<CheckResult> completenessHits(Map<String, CheckResult> results) {
        java.util.Set<String> completeness = RuleCatalog.checkpoints().stream()
                .filter(cp -> cp.executorType() == RuleCheckpoint.ExecutorType.COMPLETENESS)
                .map(RuleCheckpoint::checkpointId).collect(Collectors.toSet());
        return results.values().stream()
                .filter(r -> completeness.contains(r.checkpointId()) && r.outcome() == Outcome.HIT)
                .toList();
    }

    private static void check(String name, boolean ok) {
        assertions++;
        if (!ok) {
            failures++;
            System.out.println("FAIL " + name);
        }
    }
}
