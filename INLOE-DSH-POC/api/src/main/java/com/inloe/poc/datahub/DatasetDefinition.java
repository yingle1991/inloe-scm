package com.inloe.poc.datahub;

import java.util.List;

/** 数据集定义：一张经审核的只读物理表及其字段/指标/权限语义。 */
public record DatasetDefinition(
        String id,
        String name,
        String description,
        String physicalTable,
        String sourceType,
        String status,
        String rowScopeColumn,
        List<String> allowedKbScopeIds,
        List<String> primaryKeyColumns,
        List<String> defaultMetrics,
        String freshnessAt,
        long rowCount,
        List<DatasetField> fields,
        List<MetricDefinition> metrics) {

    public DatasetDefinition {
        allowedKbScopeIds = allowedKbScopeIds == null ? List.of() : List.copyOf(allowedKbScopeIds);
        primaryKeyColumns = primaryKeyColumns == null ? List.of() : List.copyOf(primaryKeyColumns);
        defaultMetrics = defaultMetrics == null ? List.of() : List.copyOf(defaultMetrics);
        fields = fields == null ? List.of() : List.copyOf(fields);
        metrics = metrics == null ? List.of() : List.copyOf(metrics);
    }

    public DatasetField field(String fieldCode) {
        return fields.stream().filter(field -> field.fieldCode().equals(fieldCode))
                .findFirst().orElse(null);
    }

    public MetricDefinition metric(String metricCode) {
        return metrics.stream().filter(metric -> metric.metricCode().equals(metricCode))
                .findFirst().orElse(null);
    }

    public boolean active() {
        return "ACTIVE".equalsIgnoreCase(status);
    }

    public boolean allowsKbScope(List<String> kbScopeIds) {
        if (allowedKbScopeIds.isEmpty() || kbScopeIds == null || kbScopeIds.isEmpty()) return false;
        return kbScopeIds.stream().anyMatch(allowedKbScopeIds::contains);
    }
}
