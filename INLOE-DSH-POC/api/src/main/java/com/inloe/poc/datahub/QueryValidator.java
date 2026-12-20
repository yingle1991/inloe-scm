package com.inloe.poc.datahub;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/** 按数据集元数据校验结构化查询：字段、操作符、枚举、范围、指标、分组与排序全部白名单化。 */
@Component
public class QueryValidator {

    public record ResolvedFilter(DatasetField field, String op, Object value) {
    }

    public record SortSpec(String field, String order) {
    }

    public record ValidatedQuery(
            DatasetDefinition dataset,
            List<ResolvedFilter> filters,
            List<String> groupBy,
            List<MetricDefinition> metrics,
            List<SortSpec> sort,
            int limit,
            int offset) {

        public ValidatedQuery {
            filters = List.copyOf(filters);
            groupBy = List.copyOf(groupBy);
            metrics = List.copyOf(metrics);
            sort = List.copyOf(sort);
        }

        public List<String> filterKeys() {
            return filters.stream().map(filter -> filter.field().fieldCode()).toList();
        }
    }

    public ValidatedQuery validate(DataQuery query, DatasetDefinition dataset) {
        List<ResolvedFilter> filters = new ArrayList<>();
        for (Map.Entry<String, DataQuery.Filter> entry : query.filters().entrySet()) {
            String fieldCode = entry.getKey();
            DatasetField field = dataset.field(fieldCode);
            if (field == null) {
                throw DatahubErrors.invalid("不支持的筛选字段：" + fieldCode
                        + "（可选：" + allowedFilterFields(dataset) + "）");
            }
            if (!field.filterable() || field.sensitive()) {
                throw DatahubErrors.invalid("字段不允许筛选：" + fieldCode);
            }
            DataQuery.Filter condition = entry.getValue();
            String op = condition.op();
            if (!allowedOps(field).contains(op)) {
                throw DatahubErrors.invalid("字段 " + fieldCode + " 不支持操作符 " + op
                        + "（可选：" + String.join("/", allowedOps(field)) + "）");
            }
            Object normalized = normalize(field, op, condition.value());
            filters.add(new ResolvedFilter(field, op, normalized));
        }

        if (dataset.rowScopeColumn() != null && !dataset.rowScopeColumn().isBlank()) {
            DatasetField scopeField = dataset.field(dataset.rowScopeColumn());
            if (scopeField == null) {
                throw DatahubErrors.unavailable("数据集范围字段未在元数据中定义：" + dataset.id());
            }
            ResolvedFilter scopeFilter = filters.stream()
                    .filter(filter -> filter.field().fieldCode().equals(dataset.rowScopeColumn()))
                    .findFirst().orElse(null);
            if (scopeFilter == null) {
                throw DatahubErrors.invalid("数据集 " + dataset.id() + " 必须提供范围筛选字段："
                        + dataset.rowScopeColumn());
            }
            if (!"eq".equals(scopeFilter.op()) && !"in".equals(scopeFilter.op())) {
                throw DatahubErrors.invalid("范围筛选字段 " + dataset.rowScopeColumn()
                        + " 仅支持 eq 或 in");
            }
        }

        List<String> groupBy = new ArrayList<>();
        for (String fieldCode : query.groupBy()) {
            DatasetField field = dataset.field(fieldCode);
            if (field == null) {
                throw DatahubErrors.invalid("不支持的分组字段：" + fieldCode
                        + "（可选：" + allowedGroupFields(dataset) + "）");
            }
            if (!field.groupable() || field.sensitive()) {
                throw DatahubErrors.invalid("字段不允许分组：" + fieldCode);
            }
            groupBy.add(fieldCode);
        }

        List<MetricDefinition> metrics = resolveMetrics(query, dataset, !groupBy.isEmpty());

        List<SortSpec> sort = new ArrayList<>();
        for (DataQuery.SortSpec spec : query.sort()) {
            String order = spec.order() == null ? "asc" : spec.order();
            if (!"asc".equals(order) && !"desc".equals(order)) {
                throw DatahubErrors.invalid("排序方向仅支持 asc/desc");
            }
            if (groupBy.isEmpty()) {
                DatasetField field = dataset.field(spec.field());
                if (field == null || !field.sortable() || field.sensitive()) {
                    throw DatahubErrors.invalid("不支持按字段排序：" + spec.field()
                            + "（可选：" + allowedSortFields(dataset) + "）");
                }
            } else if (groupBy.contains(spec.field())) {
                DatasetField field = dataset.field(spec.field());
                if (field == null || !field.sortable() || field.sensitive()) {
                    throw DatahubErrors.invalid("分组字段不支持排序：" + spec.field());
                }
            } else if (!sortableGroupMetric(dataset, spec.field())) {
                throw DatahubErrors.invalid("分组查询仅支持按分组字段或指标编码排序：" + spec.field());
            }
            sort.add(new SortSpec(spec.field(), order));
        }

        return new ValidatedQuery(dataset, filters, groupBy, metrics, sort,
                query.limit(), query.offset());
    }

    private List<MetricDefinition> resolveMetrics(DataQuery query, DatasetDefinition dataset,
            boolean grouping) {
        List<String> codes = query.metrics().isEmpty() ? dataset.defaultMetrics() : query.metrics();
        boolean explicit = !query.metrics().isEmpty();
        List<MetricDefinition> metrics = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (String code : codes) {
            MetricDefinition metric = dataset.metric(code);
            if (metric == null) {
                if (explicit) {
                    throw DatahubErrors.invalid("不支持的指标：" + code
                            + "（可选：" + allowedMetricCodes(dataset) + "）");
                }
                throw DatahubErrors.unavailable("数据集默认指标未在元数据中定义：" + dataset.id() + "/" + code);
            }
            if (!validMetricDefinition(metric)) {
                throw DatahubErrors.unavailable("数据集指标定义非法：" + dataset.id() + "/" + code);
            }
            if (grouping && !metric.groupable()) {
                throw DatahubErrors.invalid("指标不允许用于分组统计：" + code);
            }
            if (seen.add(code)) metrics.add(metric);
        }
        return metrics;
    }

    private static boolean validMetricDefinition(MetricDefinition metric) {
        String agg = metric.aggType() == null ? "" : metric.aggType().toUpperCase();
        if (!Set.of("COUNT", "SUM", "AVG", "MAX", "MIN").contains(agg)) return false;
        if ("COUNT".equals(agg) && "*".equals(metric.physicalColumn())) return true;
        return metric.physicalColumn() != null && !metric.physicalColumn().isBlank();
    }

    private static boolean sortableGroupMetric(DatasetDefinition dataset, String code) {
        if ("totalCount".equals(code)) return true;
        MetricDefinition metric = dataset.metric(code);
        return metric != null && metric.groupable();
    }

    private Object normalize(DatasetField field, String op, Object raw) {
        if ("contains".equals(op)) {
            if (!"string".equals(field.dataType())) {
                throw DatahubErrors.invalid("字段 " + field.fieldCode() + " 不支持 contains");
            }
            return normalizeText(raw, field.fieldCode());
        }
        if ("in".equals(op)) {
            if (!(raw instanceof List<?> list)) {
                throw DatahubErrors.invalid("字段 " + field.fieldCode() + " 的 in 值应为数组");
            }
            LinkedHashSet<Object> values = new LinkedHashSet<>();
            for (Object item : list) {
                values.add(normalizeScalar(field, item));
            }
            return List.copyOf(values);
        }
        if ("between".equals(op)) {
            if (!"decimal".equals(field.dataType()) && !"date".equals(field.dataType())) {
                throw DatahubErrors.invalid("字段 " + field.fieldCode() + " 不支持 between");
            }
            if (!(raw instanceof List<?> list) || list.size() != 2) {
                throw DatahubErrors.invalid("字段 " + field.fieldCode() + " 的 between 值应为 [下限, 上限]");
            }
            Object lower = normalizeScalar(field, list.get(0));
            Object upper = normalizeScalar(field, list.get(1));
            if (compare(lower, upper) > 0) {
                throw DatahubErrors.invalid("字段 " + field.fieldCode() + " 的 between 下限不能大于上限");
            }
            return List.of(lower, upper);
        }
        if ("gte".equals(op) || "lte".equals(op)) {
            if (!"decimal".equals(field.dataType()) && !"date".equals(field.dataType())) {
                throw DatahubErrors.invalid("字段 " + field.fieldCode() + " 不支持 " + op);
            }
        }
        return normalizeScalar(field, raw);
    }

    private Object normalizeScalar(DatasetField field, Object raw) {
        String type = field.dataType();
        if ("decimal".equals(type)) {
            if (!(raw instanceof Number number)) {
                throw DatahubErrors.invalid("字段 " + field.fieldCode() + " 应为数字");
            }
            if ((number instanceof Double d && !Double.isFinite(d))
                    || (number instanceof Float f && !Float.isFinite(f))) {
                throw DatahubErrors.invalid("字段 " + field.fieldCode() + " 不是有限数字");
            }
            try {
                return new BigDecimal(number.toString());
            } catch (NumberFormatException e) {
                throw DatahubErrors.invalid("字段 " + field.fieldCode() + " 不是合法数字");
            }
        }
        if ("date".equals(type)) {
            if (!(raw instanceof String text)) {
                throw DatahubErrors.invalid("字段 " + field.fieldCode() + " 应为 YYYY-MM-DD 日期");
            }
            String value = text.trim();
            if (value.isEmpty() || value.length() > 10) {
                throw DatahubErrors.invalid("字段 " + field.fieldCode() + " 应为 YYYY-MM-DD 日期");
            }
            try {
                return LocalDate.parse(value);
            } catch (DateTimeParseException e) {
                throw DatahubErrors.invalid("字段 " + field.fieldCode() + " 应为 YYYY-MM-DD 日期");
            }
        }
        if ("boolean".equals(type)) {
            if (!(raw instanceof Boolean)) {
                throw DatahubErrors.invalid("字段 " + field.fieldCode() + " 应为布尔值");
            }
            return raw;
        }
        if ("string".equals(type) || "enum".equals(type)) {
            String value = normalizeText(raw, field.fieldCode());
            if ("enum".equals(type) && !field.enumValues().isEmpty()
                    && !field.enumValues().contains(value)) {
                throw DatahubErrors.invalid("字段 " + field.fieldCode() + " 取值不在枚举内："
                        + value + "（可选：" + String.join("、", field.enumValues()) + "）");
            }
            return value;
        }
        throw DatahubErrors.unavailable("字段元数据类型不支持：" + field.fieldCode() + "/" + type);
    }

    private static String normalizeText(Object raw, String fieldCode) {
        if (!(raw instanceof String text)) {
            throw DatahubErrors.invalid("字段 " + fieldCode + " 应为字符串");
        }
        String value = text.trim();
        if (value.isEmpty()) {
            throw DatahubErrors.invalid("字段 " + fieldCode + " 不能为空");
        }
        if (value.length() > DataQuery.MAX_TEXT_LENGTH) {
            throw DatahubErrors.invalid("字段 " + fieldCode + " 值超长（上限 "
                    + DataQuery.MAX_TEXT_LENGTH + " 字符）");
        }
        return value;
    }

    private static int compare(Object left, Object right) {
        if (left instanceof BigDecimal a && right instanceof BigDecimal b) {
            return a.compareTo(b);
        }
        if (left instanceof LocalDate a && right instanceof LocalDate b) {
            return a.compareTo(b);
        }
        throw DatahubErrors.unavailable("字段范围比较类型不一致");
    }

    private static List<String> allowedOps(DatasetField field) {
        if (!field.allowedOps().isEmpty()) return field.allowedOps();
        return switch (field.dataType() == null ? "" : field.dataType()) {
            case "string" -> List.of("eq", "in", "contains");
            case "enum", "boolean" -> List.of("eq", "in");
            case "decimal", "date" -> List.of("eq", "gte", "lte", "between");
            default -> List.of();
        };
    }

    private static String allowedFilterFields(DatasetDefinition dataset) {
        return String.join("、", dataset.fields().stream()
                .filter(field -> field.filterable() && !field.sensitive())
                .map(DatasetField::fieldCode).toList());
    }

    private static String allowedGroupFields(DatasetDefinition dataset) {
        return String.join("、", dataset.fields().stream()
                .filter(field -> field.groupable() && !field.sensitive())
                .map(DatasetField::fieldCode).toList());
    }

    private static String allowedSortFields(DatasetDefinition dataset) {
        return String.join("、", dataset.fields().stream()
                .filter(field -> field.sortable() && !field.sensitive())
                .map(DatasetField::fieldCode).toList());
    }

    private static String allowedMetricCodes(DatasetDefinition dataset) {
        return String.join("、", dataset.metrics().stream().map(MetricDefinition::metricCode).toList());
    }
}
