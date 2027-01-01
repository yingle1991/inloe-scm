package com.inloe.poc.issuer.facts;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 一条结构化事实（对应 issuer_document_fact 一行）。
 * sourceKind：metadata 元数据 / rule 规则路 / model 模型路 / manual 人工修正。
 * 置信度分级：表格单元格 &gt; 正文正则 &gt; 模型抽取（dev-plan §3.2）。
 */
public record FactValue(
        String fieldName,
        String valueText,
        BigDecimal valueNum,
        LocalDate valueDate,
        String unit,
        double confidence,
        String sourceKind,
        String evidenceQuote) {

    public static FactValue num(String field, BigDecimal value, String unit,
            double confidence, String sourceKind, String evidence) {
        return new FactValue(field, value == null ? null : value.toPlainString(),
                value, null, unit, confidence, sourceKind, evidence);
    }

    public static FactValue date(String field, LocalDate value,
            double confidence, String sourceKind, String evidence) {
        return new FactValue(field, value == null ? null : value.toString(),
                null, value, "date", confidence, sourceKind, evidence);
    }
}
