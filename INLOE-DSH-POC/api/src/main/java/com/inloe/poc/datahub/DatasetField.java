package com.inloe.poc.datahub;

import java.util.List;

/** 字段语义元数据：对外只暴露逻辑字段名，物理列仅由服务端 SQL 规划器使用。 */
public record DatasetField(
        String fieldCode,
        String physicalColumn,
        String displayName,
        String dataType,
        String semanticType,
        String unit,
        List<String> enumValues,
        List<String> allowedOps,
        List<String> searchColumns,
        boolean searchable,
        boolean filterable,
        boolean sortable,
        boolean groupable,
        boolean aggregatable,
        String sensitiveLevel,
        List<String> synonyms,
        int sortOrder) {

    public DatasetField {
        enumValues = enumValues == null ? List.of() : List.copyOf(enumValues);
        allowedOps = allowedOps == null ? List.of() : List.copyOf(allowedOps);
        searchColumns = searchColumns == null ? List.of() : List.copyOf(searchColumns);
        synonyms = synonyms == null ? List.of() : List.copyOf(synonyms);
    }

    public boolean sensitive() {
        return "SENSITIVE".equalsIgnoreCase(sensitiveLevel);
    }

    public boolean hasSearchColumns() {
        return !searchColumns.isEmpty();
    }
}
