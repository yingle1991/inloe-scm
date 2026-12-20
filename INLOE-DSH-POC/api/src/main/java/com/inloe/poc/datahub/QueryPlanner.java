package com.inloe.poc.datahub;

import java.sql.Date;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * 将已校验的结构化查询编译为参数化只读 SQL。
 * 表名、物理列、聚合表达式全部来自服务端元数据；模型输入只进入 WHERE 的 ? 参数和 LIMIT/OFFSET。
 */
@Component
public class QueryPlanner {

    private static final Pattern IDENTIFIER = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]{0,127}$");

    public record QueryPlan(
            String summarySql,
            List<Object> summaryArgs,
            String rowsSql,
            List<Object> rowsArgs,
            String groupCountSql,
            List<Object> groupCountArgs,
            boolean grouped,
            List<DatasetField> projectedFields,
            List<MetricDefinition> metrics) {

        public QueryPlan {
            summaryArgs = List.copyOf(summaryArgs);
            rowsArgs = List.copyOf(rowsArgs);
            groupCountArgs = groupCountArgs == null ? List.of() : List.copyOf(groupCountArgs);
            projectedFields = List.copyOf(projectedFields);
            metrics = List.copyOf(metrics);
        }
    }

    private record Where(String sql, List<Object> args) {
    }

    public QueryPlan plan(QueryValidator.ValidatedQuery query) {
        DatasetDefinition dataset = query.dataset();
        String table = identifier(dataset.physicalTable(), "物理表名");
        Where where = buildWhere(query, table);
        List<MetricDefinition> metrics = query.metrics().stream()
                .filter(metric -> !"totalCount".equals(metric.metricCode()))
                .toList();

        String summarySql = "SELECT COUNT(*) AS totalCount"
                + metricSelect(metrics, query.metrics())
                + " FROM " + table + where.sql();

        if (!query.groupBy().isEmpty()) {
            return buildGrouped(query, dataset, table, where, metrics, summarySql);
        }
        return buildDetail(query, dataset, table, where, metrics, summarySql);
    }

    private QueryPlan buildDetail(QueryValidator.ValidatedQuery query, DatasetDefinition dataset,
            String table, Where where, List<MetricDefinition> metrics, String summarySql) {
        List<DatasetField> fields = dataset.fields().stream()
                .filter(field -> field.physicalColumn() != null && !field.physicalColumn().isBlank())
                .filter(field -> !field.sensitive())
                .toList();
        if (fields.isEmpty()) {
            throw new IllegalStateException("数据集没有可返回字段：" + dataset.id());
        }
        List<String> selectParts = new ArrayList<>();
        for (DatasetField field : fields) {
            selectParts.add(identifier(field.physicalColumn(), "物理列名")
                    + " AS " + identifier(field.fieldCode(), "逻辑字段名"));
        }
        List<String> orderParts = new ArrayList<>();
        Set<String> sortedColumns = new HashSet<>();
        for (QueryValidator.SortSpec spec : query.sort()) {
            DatasetField field = dataset.field(spec.field());
            if (field == null || field.physicalColumn() == null) {
                throw new IllegalStateException("排序字段缺少物理列：" + spec.field());
            }
            String column = identifier(field.physicalColumn(), "物理列名");
            orderParts.add(column + " " + ("desc".equals(spec.order()) ? "DESC" : "ASC"));
            sortedColumns.add(column);
        }
        for (String primaryKey : dataset.primaryKeyColumns()) {
            String column = identifier(primaryKey, "主键列");
            if (sortedColumns.add(column)) {
                orderParts.add(column + " ASC");
            }
        }
        String rowsSql = "SELECT " + String.join(", ", selectParts)
                + " FROM " + table + where.sql()
                + (orderParts.isEmpty() ? "" : " ORDER BY " + String.join(", ", orderParts))
                + " LIMIT ? OFFSET ?";
        List<Object> rowsArgs = new ArrayList<>(where.args());
        rowsArgs.add(query.limit());
        rowsArgs.add(query.offset());
        return new QueryPlan(summarySql, where.args(), rowsSql, rowsArgs,
                null, List.of(), false, fields, metrics);
    }

    private QueryPlan buildGrouped(QueryValidator.ValidatedQuery query, DatasetDefinition dataset,
            String table, Where where, List<MetricDefinition> metrics, String summarySql) {
        List<DatasetField> groupFields = new ArrayList<>();
        List<String> groupColumns = new ArrayList<>();
        List<String> selectParts = new ArrayList<>();
        for (String fieldCode : query.groupBy()) {
            DatasetField field = dataset.field(fieldCode);
            if (field == null || field.physicalColumn() == null) {
                throw new IllegalStateException("分组字段缺少物理列：" + fieldCode);
            }
            String column = identifier(field.physicalColumn(), "物理列名");
            groupFields.add(field);
            groupColumns.add(column);
            selectParts.add(column + " AS " + identifier(field.fieldCode(), "逻辑字段名"));
        }
        selectParts.add("COUNT(*) AS totalCount");
        selectParts.addAll(metricParts(metrics, query.metrics()));

        List<String> orderParts = new ArrayList<>();
        Set<String> ordered = new HashSet<>();
        for (QueryValidator.SortSpec spec : query.sort()) {
            if (query.groupBy().contains(spec.field())) {
                DatasetField field = dataset.field(spec.field());
                if (field == null || field.physicalColumn() == null) {
                    throw new IllegalStateException("分组排序字段缺少物理列：" + spec.field());
                }
                String column = identifier(field.physicalColumn(), "物理列名");
                orderParts.add(column + " " + ("desc".equals(spec.order()) ? "DESC" : "ASC"));
                ordered.add(column);
            } else {
                String alias = identifier(spec.field(), "指标编码");
                orderParts.add(alias + " " + ("desc".equals(spec.order()) ? "DESC" : "ASC"));
            }
        }
        for (String column : groupColumns) {
            if (ordered.add(column)) {
                orderParts.add(column + " ASC");
            }
        }
        String rowsSql = "SELECT " + String.join(", ", selectParts)
                + " FROM " + table + where.sql()
                + " GROUP BY " + String.join(", ", groupColumns)
                + (orderParts.isEmpty() ? "" : " ORDER BY " + String.join(", ", orderParts))
                + " LIMIT ? OFFSET ?";
        List<Object> rowsArgs = new ArrayList<>(where.args());
        rowsArgs.add(query.limit());
        rowsArgs.add(query.offset());
        String groupCountSql = "SELECT COUNT(*) AS total FROM (SELECT 1 FROM " + table + where.sql()
                + " GROUP BY " + String.join(", ", groupColumns) + ") AS grouped_rows";
        return new QueryPlan(summarySql, where.args(), rowsSql, rowsArgs,
                groupCountSql, where.args(), true, groupFields, metrics);
    }

    private Where buildWhere(QueryValidator.ValidatedQuery query, String table) {
        List<String> conditions = new ArrayList<>();
        List<Object> args = new ArrayList<>();
        for (QueryValidator.ResolvedFilter filter : query.filters()) {
            DatasetField field = filter.field();
            String op = filter.op();
            if ("contains".equals(op)) {
                List<String> columns = field.hasSearchColumns()
                        ? field.searchColumns()
                        : (field.physicalColumn() == null || field.physicalColumn().isBlank()
                        ? List.of() : List.of(field.physicalColumn()));
                if (columns.isEmpty()) {
                    throw new IllegalStateException("检索字段缺少物理列：" + field.fieldCode());
                }
                List<String> parts = new ArrayList<>();
                for (String column : columns) {
                    parts.add("LOCATE(?, " + identifier(column, "物理列名") + ") > 0");
                    args.add(filter.value());
                }
                conditions.add(parts.size() == 1 ? parts.get(0) : "(" + String.join(" OR ", parts) + ")");
                continue;
            }
            String column = identifier(field.physicalColumn(), "物理列名");
            switch (op) {
                case "eq" -> {
                    conditions.add(column + " = ?");
                    args.add(bindValue(filter.value()));
                }
                case "in" -> {
                    @SuppressWarnings("unchecked")
                    List<Object> values = (List<Object>) filter.value();
                    conditions.add(column + " IN (" + placeholders(values.size()) + ")");
                    for (Object value : values) {
                        args.add(bindValue(value));
                    }
                }
                case "gte" -> {
                    conditions.add(column + " >= ?");
                    args.add(bindValue(filter.value()));
                }
                case "lte" -> {
                    conditions.add(column + " <= ?");
                    args.add(bindValue(filter.value()));
                }
                case "between" -> {
                    @SuppressWarnings("unchecked")
                    List<Object> values = (List<Object>) filter.value();
                    conditions.add(column + " >= ? AND " + column + " <= ?");
                    args.add(bindValue(values.get(0)));
                    args.add(bindValue(values.get(1)));
                }
                default -> throw new IllegalStateException("不支持的过滤操作符：" + op);
            }
        }
        String sql = conditions.isEmpty() ? "" : " WHERE " + String.join(" AND ", conditions);
        return new Where(sql, args);
    }

    private String metricSelect(List<MetricDefinition> metrics, List<MetricDefinition> allMetrics) {
        List<String> parts = metricParts(metrics, allMetrics);
        return parts.isEmpty() ? "" : ", " + String.join(", ", parts);
    }

    private List<String> metricParts(List<MetricDefinition> metrics, List<MetricDefinition> allMetrics) {
        List<String> parts = new ArrayList<>();
        for (MetricDefinition metric : allMetrics) {
            if ("totalCount".equals(metric.metricCode())) continue;
            String agg = metric.aggType().toUpperCase();
            String alias = identifier(metric.metricCode(), "指标编码");
            String column = "*".equals(metric.physicalColumn())
                    ? "*" : identifier(metric.physicalColumn(), "聚合列");
            parts.add(switch (agg) {
                case "COUNT" -> "COUNT(" + column + ") AS " + alias;
                case "SUM" -> "COALESCE(SUM(" + column + "), 0) AS " + alias;
                case "AVG", "MAX", "MIN" -> agg + "(" + column + ") AS " + alias;
                default -> throw new IllegalStateException("不支持的聚合类型：" + agg);
            });
        }
        return parts;
    }

    private static String identifier(String value, String label) {
        if (value == null || !IDENTIFIER.matcher(value).matches()) {
            throw new IllegalStateException("元数据" + label + "非法：" + value);
        }
        return value;
    }

    private static Object bindValue(Object value) {
        if (value instanceof java.time.LocalDate date) return Date.valueOf(date);
        if (value instanceof Boolean bool) return bool ? 1 : 0;
        return value;
    }

    private static String placeholders(int count) {
        return String.join(", ", java.util.Collections.nCopies(count, "?"));
    }
}
