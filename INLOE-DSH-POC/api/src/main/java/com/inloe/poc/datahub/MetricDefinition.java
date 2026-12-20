package com.inloe.poc.datahub;

/** 指标语义元数据：模型只能引用白名单指标编码，不能自行拼接聚合表达式。 */
public record MetricDefinition(
        String metricCode,
        String displayName,
        String aggType,
        String physicalColumn,
        String unit,
        String description,
        boolean groupable,
        String nullablePolicy) {
}
