package com.inloe.poc.datahub;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** 执行查询规划器生成的只读参数化 SQL，超时时间固定为 5 秒。 */
@Component
public class DatasetConnector {

    public static final int QUERY_TIMEOUT_SECONDS = 5;

    private final JdbcTemplate jdbc;

    public DatasetConnector(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record Page(
            long totalCount,
            Map<String, Object> summary,
            long groupTotal,
            List<Map<String, Object>> groups,
            List<Map<String, Object>> rows) {
    }

    public Page execute(QueryPlanner.QueryPlan plan) {
        Map<String, Object> summary = querySummary(plan);
        long totalCount = toLong(summary.get("totalCount"));
        if (plan.grouped()) {
            long groupTotal = queryGroupCount(plan);
            List<Map<String, Object>> groups = queryRows(
                    plan.rowsSql(), plan.rowsArgs(), plan.projectedFields());
            return new Page(totalCount, summary, groupTotal, groups, List.of());
        }
        List<Map<String, Object>> rows = queryRows(
                plan.rowsSql(), plan.rowsArgs(), plan.projectedFields());
        return new Page(totalCount, summary, totalCount, List.of(), rows);
    }

    private Map<String, Object> querySummary(QueryPlanner.QueryPlan plan) {
        Map<String, String> aggByCode = new HashMap<>();
        for (MetricDefinition metric : plan.metrics()) {
            aggByCode.put(metric.metricCode(), metric.aggType().toUpperCase());
        }
        return query(plan.summarySql(), plan.summaryArgs(), rs -> {
            if (!rs.next()) {
                return Map.of();
            }
            ResultSetMetaData meta = rs.getMetaData();
            Map<String, Object> summary = new LinkedHashMap<>();
            for (int i = 1; i <= meta.getColumnCount(); i++) {
                String label = meta.getColumnLabel(i);
                Object value = rs.getObject(i);
                if ("totalCount".equals(label) || "COUNT".equals(aggByCode.get(label))) {
                    summary.put(label, toLong(value));
                } else {
                    summary.put(label, toBigDecimalOrNull(value));
                }
            }
            return summary;
        });
    }

    private long queryGroupCount(QueryPlanner.QueryPlan plan) {
        if (plan.groupCountSql() == null) {
            return 0L;
        }
        return query(plan.groupCountSql(), plan.groupCountArgs(),
                rs -> rs.next() ? toLong(rs.getObject(1)) : 0L);
    }

    private List<Map<String, Object>> queryRows(String sql, List<Object> args,
            List<DatasetField> fields) {
        Map<String, String> dataTypes = new HashMap<>();
        for (DatasetField field : fields) {
            dataTypes.put(field.fieldCode(), field.dataType());
        }
        return query(sql, args, rs -> {
            ResultSetMetaData meta = rs.getMetaData();
            int columnCount = meta.getColumnCount();
            List<Map<String, Object>> rows = new ArrayList<>();
            while (rs.next()) {
                Map<String, Object> row = new LinkedHashMap<>();
                for (int i = 1; i <= columnCount; i++) {
                    String label = meta.getColumnLabel(i);
                    Object value = rs.getObject(i);
                    if (value == null) continue;
                    row.put(label, convertValue(label, value, dataTypes.get(label)));
                }
                rows.add(row);
            }
            return rows;
        });
    }

    private <T> T query(String sql, List<Object> args,
            org.springframework.jdbc.core.ResultSetExtractor<T> extractor) {
        return jdbc.query(connection -> {
            PreparedStatement statement = connection.prepareStatement(sql);
            statement.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
            return statement;
        }, statement -> bindArgs(statement, args), extractor);
    }

    private static void bindArgs(PreparedStatement statement, List<Object> args) throws SQLException {
        for (int i = 0; i < args.size(); i++) {
            Object value = args.get(i);
            int index = i + 1;
            if (value == null) {
                statement.setObject(index, null);
            } else if (value instanceof BigDecimal decimal) {
                statement.setBigDecimal(index, decimal);
            } else if (value instanceof java.sql.Date date) {
                statement.setDate(index, date);
            } else if (value instanceof Integer number) {
                statement.setInt(index, number);
            } else if (value instanceof Long number) {
                statement.setLong(index, number);
            } else if (value instanceof String text) {
                statement.setString(index, text);
            } else if (value instanceof Boolean bool) {
                statement.setInt(index, bool ? 1 : 0);
            } else {
                statement.setObject(index, value);
            }
        }
    }

    private static Object convertValue(String label, Object value, String dataType) {
        if (value instanceof java.sql.Date date) {
            return date.toLocalDate().toString();
        }
        if (value instanceof Timestamp timestamp) {
            return timestamp.toLocalDateTime().toString();
        }
        if (value instanceof java.sql.Time time) {
            return time.toLocalTime().toString();
        }
        if (value instanceof byte[] bytes) {
            return new String(bytes, StandardCharsets.UTF_8);
        }
        if ("boolean".equals(dataType) || "relatedTransaction".equals(label)) {
            if (value instanceof Boolean bool) return bool;
            if (value instanceof Number number) return number.intValue() != 0;
        }
        return value;
    }

    private static long toLong(Object value) {
        if (value instanceof Number number) return number.longValue();
        if (value == null) return 0L;
        try {
            return Long.parseLong(value.toString());
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    private static BigDecimal toBigDecimalOrNull(Object value) {
        if (value == null) return null;
        if (value instanceof BigDecimal decimal) return decimal;
        if (value instanceof Number number) return new BigDecimal(number.toString());
        try {
            return new BigDecimal(value.toString());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
