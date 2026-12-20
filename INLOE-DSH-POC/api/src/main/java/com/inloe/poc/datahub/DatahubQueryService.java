package com.inloe.poc.datahub;

import com.inloe.poc.bid.tools.BidToolException;
import java.sql.SQLTimeoutException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.stereotype.Service;

/** 数据中台查询编排：元数据校验 → 权限 → 规划 → 只读执行 → 审计。 */
@Service
public class DatahubQueryService {

    private static final Logger log = LoggerFactory.getLogger(DatahubQueryService.class);
    private static final Pattern DATASET_ID = Pattern.compile("^[a-z][a-z0-9_]{1,63}$");

    private final DatasetRegistry registry;
    private final QueryValidator validator;
    private final QueryPlanner planner;
    private final DatasetConnector connector;
    private final DatahubAuditService audit;

    public DatahubQueryService(DatasetRegistry registry, QueryValidator validator,
            QueryPlanner planner, DatasetConnector connector, DatahubAuditService audit) {
        this.registry = registry;
        this.validator = validator;
        this.planner = planner;
        this.connector = connector;
        this.audit = audit;
    }

    public Map<String, Object> describe(String tenantId, String taskId, List<String> kbScopeIds,
            String datasetParam) {
        long started = System.nanoTime();
        String datasetId = "unknown";
        try {
            datasetId = validateDatasetId(datasetParam);
            DatasetDefinition dataset = requireDataset(datasetId);
            requireScope(dataset, kbScopeIds);
            Map<String, Object> result = describePayload(dataset);
            audit.record(tenantId, taskId, dataset.id(), "describe", "SUCCESS",
                    List.of(), List.of(), List.of(), List.of(), null, null,
                    0, 0, elapsedMillis(started), null);
            return result;
        } catch (RuntimeException e) {
            audit.record(tenantId, taskId, datasetId, "describe", "FAILED",
                    List.of(), List.of(), List.of(), List.of(), null, null,
                    0, 0, elapsedMillis(started), errorCode(e));
            throw mapped(e, datasetId);
        }
    }

    public Map<String, Object> query(String tenantId, String taskId, List<String> kbScopeIds,
            Map<String, Object> params) {
        long started = System.nanoTime();
        String datasetLabel = "unknown";
        DataQuery parsed = null;
        QueryValidator.ValidatedQuery validated = null;
        try {
            parsed = DataQuery.from(params == null ? Map.of() : params);
            datasetLabel = validateDatasetId(parsed.dataset());
            DatasetDefinition dataset = requireDataset(datasetLabel);
            requireScope(dataset, kbScopeIds);
            validated = validator.validate(parsed, dataset);
            QueryPlanner.QueryPlan plan = planner.plan(validated);
            DatasetConnector.Page page = connector.execute(plan);
            Map<String, Object> result = buildResult(dataset, validated, page);
            audit.record(tenantId, taskId, dataset.id(), "query", "SUCCESS",
                    validated.filterKeys(), validated.groupBy(), metricCodes(validated),
                    sortLabels(validated), validated.limit(), validated.offset(),
                    toLong(result.get("total")), toInt(result.get("returned")),
                    elapsedMillis(started), null);
            return result;
        } catch (RuntimeException e) {
            List<String> filterKeys = validated != null ? validated.filterKeys()
                    : (parsed != null ? List.copyOf(parsed.filters().keySet()) : List.of());
            List<String> groupBy = validated != null ? validated.groupBy()
                    : (parsed != null ? parsed.groupBy() : List.of());
            List<String> metrics = validated != null ? metricCodes(validated)
                    : (parsed != null ? parsed.metrics() : List.of());
            List<String> sort = validated != null ? sortLabels(validated)
                    : (parsed != null ? parsedSortLabels(parsed.sort()) : List.of());
            Integer limit = validated != null ? validated.limit()
                    : (parsed != null ? parsed.limit() : null);
            Integer offset = validated != null ? validated.offset()
                    : (parsed != null ? parsed.offset() : null);
            audit.record(tenantId, taskId, datasetLabel, "query", "FAILED",
                    filterKeys, groupBy, metrics, sort, limit, offset,
                    0, 0, elapsedMillis(started), errorCode(e));
            throw mapped(e, datasetLabel);
        }
    }

    private String validateDatasetId(String raw) {
        String value = raw == null ? "" : raw.trim();
        if (!DATASET_ID.matcher(value).matches()) {
            throw DatahubErrors.invalid("dataset 编码非法（仅允许小写字母、数字、下划线）");
        }
        return value;
    }

    private DatasetDefinition requireDataset(String datasetId) {
        DatasetDefinition dataset = registry.find(datasetId)
                .orElseThrow(() -> DatahubErrors.unavailable("数据集未初始化或不可用：" + datasetId));
        if (!dataset.active()) {
            throw DatahubErrors.unavailable("数据集未启用：" + datasetId);
        }
        return dataset;
    }

    private static void requireScope(DatasetDefinition dataset, List<String> kbScopeIds) {
        if (!dataset.allowsKbScope(kbScopeIds)) {
            throw DatahubErrors.forbidden("当前任务无权访问数据集：" + dataset.id());
        }
    }

    private Map<String, Object> describePayload(DatasetDefinition dataset) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("source", "datahub");
        result.put("dataset", dataset.id());
        result.put("name", dataset.name());
        result.put("description", dataset.description());
        result.put("rowScopeField", dataset.rowScopeColumn());
        List<Map<String, Object>> fields = new ArrayList<>();
        for (DatasetField field : dataset.fields()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("field", field.fieldCode());
            item.put("displayName", field.displayName());
            item.put("dataType", field.dataType());
            item.put("semanticType", field.semanticType());
            if (field.unit() != null && !field.unit().isBlank()) {
                item.put("unit", field.unit());
            }
            item.put("enumValues", field.enumValues());
            item.put("allowedOps", effectiveAllowedOps(field));
            item.put("searchable", field.searchable() || field.hasSearchColumns());
            item.put("filterable", field.filterable() && !field.sensitive());
            item.put("sortable", field.sortable() && !field.sensitive());
            item.put("groupable", field.groupable() && !field.sensitive());
            item.put("aggregatable", field.aggregatable());
            item.put("sensitive", field.sensitive());
            item.put("synonyms", field.synonyms());
            fields.add(item);
        }
        result.put("fields", fields);
        List<Map<String, Object>> metrics = new ArrayList<>();
        for (MetricDefinition metric : dataset.metrics()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("metric", metric.metricCode());
            item.put("displayName", metric.displayName());
            if (metric.unit() != null && !metric.unit().isBlank()) {
                item.put("unit", metric.unit());
            }
            item.put("description", metric.description());
            item.put("groupable", metric.groupable());
            metrics.add(item);
        }
        result.put("metrics", metrics);
        result.put("freshness", freshness(dataset));
        result.put("warnings", List.of());
        return result;
    }

    private static List<String> effectiveAllowedOps(DatasetField field) {
        if (!field.allowedOps().isEmpty()) return field.allowedOps();
        return switch (field.dataType() == null ? "" : field.dataType()) {
            case "string" -> List.of("eq", "in", "contains");
            case "enum", "boolean" -> List.of("eq", "in");
            case "decimal", "date" -> List.of("eq", "gte", "lte", "between");
            default -> List.of();
        };
    }

    private static Map<String, Object> buildResult(DatasetDefinition dataset,
            QueryValidator.ValidatedQuery query, DatasetConnector.Page page) {
        boolean grouped = !query.groupBy().isEmpty();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("source", "datahub");
        result.put("dataset", dataset.id());
        result.put("total", grouped ? page.groupTotal() : page.totalCount());
        result.put("returned", grouped ? page.groups().size() : page.rows().size());
        result.put("offset", query.offset());
        result.put("limit", query.limit());

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("totalCount", page.totalCount());
        for (MetricDefinition metric : query.metrics()) {
            if ("totalCount".equals(metric.metricCode())) continue;
            summary.put(metric.metricCode(), page.summary().get(metric.metricCode()));
        }
        result.put("summary", summary);
        result.put("groups", grouped ? page.groups() : List.of());
        result.put("rows", grouped ? List.of() : page.rows());
        result.put("freshness", freshness(dataset));
        result.put("warnings", List.of());
        return result;
    }

    private static Map<String, Object> freshness(DatasetDefinition dataset) {
        Map<String, Object> freshness = new LinkedHashMap<>();
        freshness.put("updatedAt", dataset.freshnessAt());
        freshness.put("rowCount", dataset.rowCount());
        return freshness;
    }

    private static List<String> metricCodes(QueryValidator.ValidatedQuery query) {
        return query.metrics().stream().map(MetricDefinition::metricCode).toList();
    }

    private static List<String> sortLabels(QueryValidator.ValidatedQuery query) {
        return sortLabels(query.sort());
    }

    private static List<String> sortLabels(List<QueryValidator.SortSpec> sort) {
        return sort.stream().map(spec -> spec.field() + ":" + spec.order()).toList();
    }

    private static List<String> parsedSortLabels(List<DataQuery.SortSpec> sort) {
        return sort.stream().map(spec -> spec.field() + ":" + spec.order()).toList();
    }

    private static String errorCode(RuntimeException e) {
        if (e instanceof BidToolException tool) return tool.code();
        if (isTimeout(e)) return DatahubErrors.TIMEOUT;
        if (e instanceof DataAccessException || e instanceof IllegalStateException) {
            return DatahubErrors.UNAVAILABLE;
        }
        return "UNEXPECTED";
    }

    private static RuntimeException mapped(RuntimeException e, String datasetId) {
        if (e instanceof BidToolException tool) return tool;
        if (isTimeout(e)) {
            return DatahubErrors.timeout("数据查询超时（超过 5 秒），请收窄筛选条件或减少返回条数");
        }
        if (e instanceof DataAccessException || e instanceof IllegalStateException) {
            log.warn("数据中台查询不可用：dataset={} error={}", datasetId, e.getClass().getSimpleName());
            return DatahubErrors.unavailable("数据集暂不可用：" + datasetId);
        }
        return e;
    }

    private static boolean isTimeout(Throwable error) {
        Throwable current = error;
        while (current != null) {
            if (current instanceof QueryTimeoutException || current instanceof SQLTimeoutException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private static long elapsedMillis(long startedNanos) {
        return Math.max(0, (System.nanoTime() - startedNanos) / 1_000_000);
    }

    private static long toLong(Object value) {
        return value instanceof Number number ? number.longValue() : 0L;
    }

    private static int toInt(Object value) {
        return value instanceof Number number ? number.intValue() : 0;
    }
}
