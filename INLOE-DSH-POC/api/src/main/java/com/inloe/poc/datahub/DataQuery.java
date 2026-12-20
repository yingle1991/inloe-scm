package com.inloe.poc.datahub;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 结构化查询 DSL 的外层解析：只接受 dataset/filters/groupBy/metrics/sort/limit/offset，
 * 不接受 SQL、物理表名、物理列名或表达式；字段与操作符白名单在 QueryValidator 中按元数据校验。
 */
public record DataQuery(
        String dataset,
        Map<String, Filter> filters,
        List<String> groupBy,
        List<String> metrics,
        List<SortSpec> sort,
        int limit,
        int offset) {

    public static final int DEFAULT_LIMIT = 20;
    public static final int MAX_LIMIT = 100;
    public static final int MAX_OFFSET = 10_000;
    public static final int MAX_FILTERS = 20;
    public static final int MAX_IN_VALUES = 50;
    public static final int MAX_GROUP_BY = 3;
    public static final int MAX_SORT = 3;
    public static final int MAX_METRICS = 10;
    public static final int MAX_TEXT_LENGTH = 500;
    public static final Set<String> OPS = Set.of("eq", "in", "contains", "gte", "lte", "between");

    private static final Set<String> TOP_LEVEL_KEYS = Set.of(
            "dataset", "filters", "groupBy", "metrics", "sort", "limit", "offset");

    public record Filter(String op, Object value) {
    }

    public record SortSpec(String field, String order) {
    }

    public DataQuery {
        filters = filters == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(filters));
        groupBy = groupBy == null ? List.of() : List.copyOf(groupBy);
        metrics = metrics == null ? List.of() : List.copyOf(metrics);
        sort = sort == null ? List.of() : List.copyOf(sort);
    }

    public static DataQuery from(Map<String, Object> params) {
        Map<String, Object> input = params == null ? Map.of() : params;
        for (String key : input.keySet()) {
            if (!TOP_LEVEL_KEYS.contains(key)) {
                throw DatahubErrors.invalid("inloe_data_query 不支持参数：" + key);
            }
        }

        String dataset = requiredText(input.get("dataset"), "dataset", 64);
        Map<String, Filter> filters = parseFilters(input.get("filters"));
        List<String> groupBy = stringList(input.get("groupBy"), "groupBy", MAX_GROUP_BY);
        List<String> metrics = stringList(input.get("metrics"), "metrics", MAX_METRICS);
        List<SortSpec> sort = parseSort(input.get("sort"));
        int limit = integer(input.get("limit"), "limit", DEFAULT_LIMIT);
        if (limit < 1 || limit > MAX_LIMIT) {
            throw DatahubErrors.invalid("inloe_data_query.limit 取值范围 1.." + MAX_LIMIT);
        }
        int offset = integer(input.get("offset"), "offset", 0);
        if (offset < 0 || offset > MAX_OFFSET) {
            throw DatahubErrors.invalid("inloe_data_query.offset 取值范围 0.." + MAX_OFFSET);
        }
        return new DataQuery(dataset, filters, groupBy, metrics, sort, limit, offset);
    }

    private static Map<String, Filter> parseFilters(Object raw) {
        if (raw == null) return Map.of();
        if (!(raw instanceof Map<?, ?> map)) {
            throw DatahubErrors.invalid("inloe_data_query.filters 应为对象：{字段:{op,value}}");
        }
        if (map.size() > MAX_FILTERS) {
            throw DatahubErrors.invalid("inloe_data_query.filters 最多 " + MAX_FILTERS + " 个条件");
        }
        Map<String, Filter> filters = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (!(entry.getKey() instanceof String field) || !isFieldName(field)) {
                throw DatahubErrors.invalid("inloe_data_query.filters 字段名非法");
            }
            Object conditionRaw = entry.getValue();
            if (!(conditionRaw instanceof Map<?, ?> condition)) {
                throw DatahubErrors.invalid("inloe_data_query.filters." + field + " 应为 {op,value}");
            }
            for (Object key : condition.keySet()) {
                if (!"op".equals(key) && !"value".equals(key)) {
                    throw DatahubErrors.invalid("inloe_data_query.filters." + field
                            + " 只允许 op 与 value");
                }
            }
            Object opRaw = condition.get("op");
            if (!(opRaw instanceof String op) || !OPS.contains(op)) {
                throw DatahubErrors.invalid("inloe_data_query.filters." + field
                        + ".op 仅支持 eq/in/contains/gte/lte/between");
            }
            if (!condition.containsKey("value") || condition.get("value") == null) {
                throw DatahubErrors.invalid("inloe_data_query.filters." + field + ".value 必填");
            }
            Object value = condition.get("value");
            validateShape(field, op, value);
            filters.put(field, new Filter(op, value));
        }
        return filters;
    }

    private static void validateShape(String field, String op, Object value) {
        if ("in".equals(op)) {
            if (!(value instanceof List<?> list) || list.isEmpty()) {
                throw DatahubErrors.invalid("inloe_data_query.filters." + field
                        + ".value 在 in 下应为非空数组");
            }
            if (list.size() > MAX_IN_VALUES) {
                throw DatahubErrors.invalid("inloe_data_query.filters." + field
                        + " 的 in 值最多 " + MAX_IN_VALUES + " 个");
            }
            for (Object item : list) {
                if (item == null || item instanceof Map<?, ?> || item instanceof List<?>) {
                    throw DatahubErrors.invalid("inloe_data_query.filters." + field
                            + " 的 in 值应为标量数组");
                }
            }
            return;
        }
        if ("between".equals(op)) {
            if (!(value instanceof List<?> list) || list.size() != 2
                    || list.get(0) == null || list.get(1) == null
                    || list.get(0) instanceof Map<?, ?> || list.get(1) instanceof Map<?, ?>
                    || list.get(0) instanceof List<?> || list.get(1) instanceof List<?>) {
                throw DatahubErrors.invalid("inloe_data_query.filters." + field
                        + ".value 在 between 下应为 [下限, 上限]");
            }
            return;
        }
        if (value instanceof Map<?, ?> || value instanceof List<?>) {
            throw DatahubErrors.invalid("inloe_data_query.filters." + field
                    + ".value 在 " + op + " 下应为标量");
        }
    }

    private static List<String> stringList(Object raw, String name, int maxSize) {
        if (raw == null) return List.of();
        if (!(raw instanceof List<?> list)) {
            throw DatahubErrors.invalid("inloe_data_query." + name + " 应为字符串数组");
        }
        if (list.size() > maxSize) {
            throw DatahubErrors.invalid("inloe_data_query." + name + " 最多 " + maxSize + " 项");
        }
        Set<String> values = new LinkedHashSet<>();
        for (Object item : list) {
            String value = requiredText(item, name, 64);
            if (!values.add(value)) {
                throw DatahubErrors.invalid("inloe_data_query." + name + " 不允许重复项：" + value);
            }
        }
        return List.copyOf(values);
    }

    private static List<SortSpec> parseSort(Object raw) {
        if (raw == null) return List.of();
        if (!(raw instanceof List<?> list)) {
            throw DatahubErrors.invalid("inloe_data_query.sort 应为数组：[{field,order}]");
        }
        if (list.size() > MAX_SORT) {
            throw DatahubErrors.invalid("inloe_data_query.sort 最多 " + MAX_SORT + " 项");
        }
        List<SortSpec> specs = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> map)) {
                throw DatahubErrors.invalid("inloe_data_query.sort 每一项应为 {field,order}");
            }
            for (Object key : map.keySet()) {
                if (!"field".equals(key) && !"order".equals(key)) {
                    throw DatahubErrors.invalid("inloe_data_query.sort 只允许 field 与 order");
                }
            }
            String field = requiredText(map.get("field"), "sort.field", 64);
            if (!isFieldName(field)) {
                throw DatahubErrors.invalid("inloe_data_query.sort.field 字段名非法");
            }
            if (!seen.add(field)) {
                throw DatahubErrors.invalid("inloe_data_query.sort 不允许重复字段：" + field);
            }
            Object orderRaw = map.get("order");
            String order = orderRaw == null ? "asc" : requiredText(orderRaw, "sort.order", 8);
            if (!"asc".equals(order) && !"desc".equals(order)) {
                throw DatahubErrors.invalid("inloe_data_query.sort.order 仅支持 asc/desc");
            }
            specs.add(new SortSpec(field, order));
        }
        return List.copyOf(specs);
    }

    private static String requiredText(Object raw, String name, int maxLength) {
        if (!(raw instanceof String text)) {
            throw DatahubErrors.invalid("inloe_data_query." + name + " 应为字符串");
        }
        String value = text.trim();
        if (value.isEmpty()) {
            throw DatahubErrors.invalid("inloe_data_query." + name + " 必填");
        }
        if (value.length() > maxLength) {
            throw DatahubErrors.invalid("inloe_data_query." + name + " 超长（上限 " + maxLength + "）");
        }
        return value;
    }

    private static boolean isFieldName(String value) {
        return value != null && value.matches("^[A-Za-z][A-Za-z0-9_]{0,63}$");
    }

    private static int integer(Object raw, String name, int fallback) {
        if (raw == null) return fallback;
        if (!(raw instanceof Number number)) {
            throw DatahubErrors.invalid("inloe_data_query." + name + " 应为整数");
        }
        try {
            return new BigDecimal(number.toString()).intValueExact();
        } catch (ArithmeticException | NumberFormatException e) {
            throw DatahubErrors.invalid("inloe_data_query." + name + " 应为整数");
        }
    }
}
