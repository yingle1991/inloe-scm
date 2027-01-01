package com.inloe.poc.issuer.engine;

import com.inloe.poc.issuer.engine.CheckResult.Certainty;
import com.inloe.poc.issuer.facts.DocumentFacts;
import com.inloe.poc.issuer.facts.FactValue;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * completeness 完整性执行器（标注表 A 类 completeness 型，要素缺失类）。
 * params：elementName 要素名、synonyms 同义词组（任一命中即要素存在）、
 * synonymGroups 多组同义词（每组任一命中，全部满足才算存在，如关联关系+回避声明）、
 * textField（默认 document_text）、applicableMethods 适用采购方式（空=全部适用）、
 * methodField（默认 procurement_method）。
 * 处置：缺失命中默认 SUSPECT（检索不到≠确定缺失，可能换了说法）；
 * 方式不适用记 NA；方式未知或文本缺失记 UNJUDGED，不硬判。
 */
public final class CompletenessExecutor implements CheckpointExecutor {

    @Override
    public RuleCheckpoint.ExecutorType type() {
        return RuleCheckpoint.ExecutorType.COMPLETENESS;
    }

    @Override
    public CheckResult execute(RuleCheckpoint cp, DocumentFacts facts) {
        String element = cp.stringParam("elementName", cp.ruleName());
        List<String> synonyms = cp.listParam("synonyms");
        List<List<String>> groups = cp.groupsParam("synonymGroups");
        if (synonyms.isEmpty() && groups.isEmpty()) {
            return CheckResult.unjudged(cp, "判定点参数未配置（synonyms 同义词组缺失）");
        }

        List<String> applicable = cp.listParam("applicableMethods");
        if (!applicable.isEmpty()) {
            String methodField = cp.stringParam("methodField", FieldNames.PROCUREMENT_METHOD);
            Optional<FactValue> method = TextSupport.textFact(facts, methodField);
            if (method.isEmpty()) {
                return CheckResult.unjudged(cp,
                        "字段缺失：" + methodField + " 未抽取，无法确认要素「" + element + "」是否适用");
            }
            String normalized = normalizeMethod(method.get().valueText());
            if (applicable.stream().noneMatch(normalized::contains)) {
                return new CheckResult(cp.ruleId(), cp.checkpointId(), CheckResult.Outcome.NA,
                        Certainty.HARD, "采购方式=" + method.get().valueText(),
                        "适用方式：" + String.join("/", applicable),
                        cp.ruleName() + "：采购方式不适用，本要素不判", null);
            }
        }

        String textField = cp.stringParam("textField", FieldNames.DOCUMENT_TEXT);
        Optional<FactValue> textFact = TextSupport.textFact(facts, textField);
        if (textFact.isEmpty()) {
            return CheckResult.unjudged(cp, "字段缺失：" + textField + " 文本未抽取");
        }
        String text = textFact.get().valueText();
        String threshold = "必含要素「" + element + "」";

        List<String> missingGroups = new ArrayList<>();
        List<String> matched = new ArrayList<>();
        if (!groups.isEmpty()) {
            for (List<String> group : groups) {
                Optional<String> hit = group.stream().filter(w -> synonymHit(text, w)).findFirst();
                if (hit.isPresent()) {
                    matched.add(hit.get());
                } else {
                    missingGroups.add(String.join("/", group));
                }
            }
        } else {
            synonyms.stream().filter(w -> synonymHit(text, w)).findFirst()
                    .ifPresentOrElse(matched::add,
                            () -> missingGroups.add(String.join("/", synonyms)));
        }

        if (missingGroups.isEmpty()) {
            return CheckResult.pass(cp, "检索到「" + String.join("、", matched) + "」",
                    threshold, cp.ruleName() + "：要素存在");
        }
        return CheckResult.hit(cp, Certainty.SUSPECT,
                "未检索到「" + element + "」", threshold,
                cp.ruleName() + "：未检索到要素「" + element + "」（缺失默认疑似，待人工确认是否换说法）",
                "全文检索未命中同义词组：" + String.join("；", missingGroups));
    }

    /**
     * 同义词命中：普通词子串匹配；"regex:" 前缀走正则（#75 质保金退还
     * 「质保期满…无息支付」类间隔表述，子串词表覆盖不到）。
     */
    static boolean synonymHit(String text, String word) {
        if (word.startsWith("regex:")) {
            return java.util.regex.Pattern.compile(word.substring("regex:".length()))
                    .matcher(text).find();
        }
        return text.contains(word);
    }

    /** 方式归一：公开招标/邀请招标→招标，竞争性谈判/磋商→谈判磋商，询价→询比价。 */
    static String normalizeMethod(String method) {
        String m = method.trim();
        if (m.contains("谈判") || m.contains("磋商")) {
            return "谈判磋商";
        }
        if (m.contains("询比价") || m.contains("询价")) {
            return "询比价";
        }
        if (m.contains("单一来源")) {
            return "单一来源";
        }
        if (m.contains("直接采购")) {
            return "直接采购";
        }
        if (m.contains("竞价")) {
            return "竞价";
        }
        if (m.contains("招标")) {
            return "招标";
        }
        return m;
    }
}
