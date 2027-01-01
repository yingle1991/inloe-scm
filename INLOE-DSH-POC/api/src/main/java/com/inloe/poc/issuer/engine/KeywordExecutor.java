package com.inloe.poc.issuer.engine;

import com.inloe.poc.issuer.engine.CheckResult.Certainty;
import com.inloe.poc.issuer.facts.DocumentFacts;
import com.inloe.poc.issuer.facts.FactValue;
import java.util.List;
import java.util.Optional;

/**
 * keyword 词表执行器（标注表 A 类 keyword 型）。
 * params：words 词表（必填）、textField（默认 document_text）、
 * requiredSection 章节名关键词（只判该章节，如资格要求；全文无标题时章节不可判记 UNJUDGED）、
 * excludeSections 排除章节名关键词（命中只出现在排除章节不判）、
 * exceptionWords 等效替代词（同句出现降 suspect 待人工确认）、
 * forceSuspect 命中一律降 suspect（如排斥联合体需确认合理理由）、
 * negationGuard 否定语境护栏（默认开：不得设置/不要求等语境降 suspect）。
 * 文本字段缺失记 UNJUDGED，不猜。
 */
public final class KeywordExecutor implements CheckpointExecutor {

    @Override
    public RuleCheckpoint.ExecutorType type() {
        return RuleCheckpoint.ExecutorType.KEYWORD;
    }

    @Override
    public CheckResult execute(RuleCheckpoint cp, DocumentFacts facts) {
        List<String> words = cp.listParam("words");
        if (words.isEmpty()) {
            return CheckResult.unjudged(cp, "判定点参数未配置（words 词表缺失）");
        }
        String textField = cp.stringParam("textField", FieldNames.DOCUMENT_TEXT);
        Optional<FactValue> textFact = TextSupport.textFact(facts, textField);
        if (textFact.isEmpty()) {
            return CheckResult.unjudged(cp, "字段缺失：" + textField + " 文本未抽取");
        }
        String text = textFact.get().valueText();
        String requiredSection = cp.stringParam("requiredSection", null);
        List<String> excludeSections = cp.listParam("excludeSections");

        List<TextSupport.Section> sections = TextSupport.sections(text);
        boolean hasHeadings = sections.stream().anyMatch(s -> !s.title().isEmpty());
        if (requiredSection != null && !hasHeadings) {
            return CheckResult.unjudged(cp,
                    "章节位置不可判：全文无章节标题，无法确认命中是否位于「" + requiredSection + "」章节");
        }

        StringBuilder scoped = new StringBuilder();
        for (TextSupport.Section section : sections) {
            if (requiredSection != null && !section.title().contains(requiredSection)) {
                continue;
            }
            if (excludeSections.stream().anyMatch(section.title()::contains)) {
                continue;
            }
            scoped.append(section.body()).append('\n');
        }
        if (requiredSection != null && scoped.toString().isBlank()) {
            return CheckResult.unjudged(cp, "章节缺失：未找到「" + requiredSection + "」章节");
        }

        boolean negationGuard = cp.booleanParam("negationGuard", true);
        List<String> exceptionWords = cp.listParam("exceptionWords");
        String hardWord = null;
        String hardSentence = null;
        String suspectWord = null;
        String suspectSentence = null;
        String suspectReason = null;

        for (String sentence : TextSupport.sentences(scoped.toString())) {
            for (String word : words) {
                if (!sentence.contains(word)) {
                    continue;
                }
                if (negationGuard && TextSupport.hasNegation(sentence)) {
                    if (suspectWord == null) {
                        suspectWord = word;
                        suspectSentence = sentence;
                        suspectReason = "否定语境";
                    }
                } else if (exceptionWords.stream().anyMatch(sentence::contains)) {
                    if (suspectWord == null) {
                        suspectWord = word;
                        suspectSentence = sentence;
                        suspectReason = "同句含等效替代表述";
                    }
                } else if (hardWord == null) {
                    hardWord = word;
                    hardSentence = sentence;
                }
            }
        }

        String threshold = "词表命中即报";
        if (hardWord != null) {
            Certainty certainty = cp.booleanParam("forceSuspect", false)
                    ? Certainty.SUSPECT : certaintyOf(textFact.get());
            return CheckResult.hit(cp, certainty,
                    "命中词「" + hardWord + "」", threshold,
                    cp.ruleName() + "：命中「" + hardWord + "」"
                            + (certainty == Certainty.SUSPECT ? "（需人工确认）" : ""),
                    TextSupport.quote(hardSentence));
        }
        if (suspectWord != null) {
            return CheckResult.hit(cp, Certainty.SUSPECT,
                    "命中词「" + suspectWord + "」（" + suspectReason + "）", threshold,
                    cp.ruleName() + "：命中「" + suspectWord + "」但为" + suspectReason + "，降疑似待确认",
                    TextSupport.quote(suspectSentence));
        }
        return CheckResult.pass(cp, "词表未命中", threshold, cp.ruleName() + "：未命中词表");
    }
}
