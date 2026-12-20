package com.inloe.poc.datahub;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** 从 dh_dataset / dh_dataset_field / dh_metric 读取已登记的数据集元数据。 */
@Component
public class DatasetRegistry {

    private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() {
    };

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public DatasetRegistry(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    public Optional<DatasetDefinition> find(String datasetId) {
        List<DatasetDefinition> matches = jdbc.query(
                "SELECT id, name, description, physical_table, source_type, status, row_scope_column, "
                        + "allowed_kb_scope_ids, primary_key_columns, default_metrics, freshness_at, row_count "
                        + "FROM dh_dataset WHERE id = ?",
                (rs, rowNum) -> mapDataset(rs), datasetId);
        if (matches.isEmpty()) {
            return Optional.empty();
        }
        DatasetDefinition base = matches.get(0);
        List<DatasetField> fields = jdbc.query(
                "SELECT field_code, physical_column, display_name, data_type, semantic_type, unit, "
                        + "enum_values, allowed_ops, search_columns, searchable, filterable, sortable, "
                        + "groupable, aggregatable, sensitive_level, synonyms, sort_order "
                        + "FROM dh_dataset_field WHERE dataset_id = ? ORDER BY sort_order ASC, field_code ASC",
                (rs, rowNum) -> mapField(rs), datasetId);
        List<MetricDefinition> metrics = jdbc.query(
                "SELECT metric_code, display_name, agg_type, physical_column, unit, description, "
                        + "groupable, nullable_policy FROM dh_metric WHERE dataset_id = ? "
                        + "ORDER BY metric_code ASC",
                (rs, rowNum) -> mapMetric(rs), datasetId);
        return Optional.of(new DatasetDefinition(
                base.id(), base.name(), base.description(), base.physicalTable(), base.sourceType(),
                base.status(), base.rowScopeColumn(), base.allowedKbScopeIds(),
                base.primaryKeyColumns(), base.defaultMetrics(), base.freshnessAt(),
                base.rowCount(), fields, metrics));
    }

    private DatasetDefinition mapDataset(ResultSet rs) throws SQLException {
        Timestamp freshness = rs.getTimestamp("freshness_at");
        return new DatasetDefinition(
                rs.getString("id"),
                rs.getString("name"),
                rs.getString("description"),
                rs.getString("physical_table"),
                rs.getString("source_type"),
                rs.getString("status"),
                rs.getString("row_scope_column"),
                jsonList(rs.getString("allowed_kb_scope_ids"), "allowed_kb_scope_ids"),
                jsonList(rs.getString("primary_key_columns"), "primary_key_columns"),
                jsonList(rs.getString("default_metrics"), "default_metrics"),
                freshness == null ? null : freshness.toLocalDateTime().toString(),
                rs.getLong("row_count"),
                List.of(),
                List.of());
    }

    private DatasetField mapField(ResultSet rs) throws SQLException {
        String fieldCode = rs.getString("field_code");
        return new DatasetField(
                fieldCode,
                rs.getString("physical_column"),
                rs.getString("display_name"),
                rs.getString("data_type"),
                rs.getString("semantic_type"),
                rs.getString("unit"),
                jsonList(rs.getString("enum_values"), fieldCode + ".enum_values"),
                jsonList(rs.getString("allowed_ops"), fieldCode + ".allowed_ops"),
                jsonList(rs.getString("search_columns"), fieldCode + ".search_columns"),
                rs.getBoolean("searchable"),
                rs.getBoolean("filterable"),
                rs.getBoolean("sortable"),
                rs.getBoolean("groupable"),
                rs.getBoolean("aggregatable"),
                rs.getString("sensitive_level"),
                jsonList(rs.getString("synonyms"), fieldCode + ".synonyms"),
                rs.getInt("sort_order"));
    }

    private MetricDefinition mapMetric(ResultSet rs) throws SQLException {
        return new MetricDefinition(
                rs.getString("metric_code"),
                rs.getString("display_name"),
                rs.getString("agg_type"),
                rs.getString("physical_column"),
                rs.getString("unit"),
                rs.getString("description"),
                rs.getBoolean("groupable"),
                rs.getString("nullable_policy"));
    }

    private List<String> jsonList(String raw, String label) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        try {
            List<String> parsed = objectMapper.readValue(raw, STRING_LIST);
            if (parsed == null) {
                return List.of();
            }
            List<String> values = new ArrayList<>();
            for (String item : parsed) {
                if (item == null || item.isBlank()) {
                    throw new IllegalStateException("数据集元数据包含空值：" + label);
                }
                values.add(item.trim());
            }
            return List.copyOf(values);
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("数据集元数据 JSON 非法：" + label, e);
        }
    }
}
