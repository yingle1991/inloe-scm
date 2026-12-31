package com.inloe.poc.token;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Token 用量明细落库与聚合查询。 */
@Repository
public class TokenUsageStore {

    private static final String INSERT_SQL = """
            INSERT INTO inloe_token_usage (
              tenant_id, source, billable, user_id, username, org_id, project_id, task_id,
              session_id, agent_profile, provider_id, model_name,
              input_tokens, output_tokens, cache_read_tokens, cache_write_tokens, reasoning_tokens,
              total_tokens,
              input_unit_price, output_unit_price, cache_read_unit_price, cache_write_unit_price,
              currency, estimated_cost, priced, event_key, occurred_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;

    private static final String SUMMARY_COLUMNS = """
            COUNT(*) AS calls,
            COALESCE(SUM(CASE WHEN billable = 1 THEN 1 ELSE 0 END), 0) AS billable_calls,
            COALESCE(SUM(CASE WHEN billable = 1 AND priced = 0 THEN 1 ELSE 0 END), 0) AS unpriced_calls,
            COALESCE(SUM(total_tokens), 0) AS total_tokens,
            COALESCE(SUM(input_tokens), 0) AS input_tokens,
            COALESCE(SUM(output_tokens), 0) AS output_tokens,
            COALESCE(SUM(cache_read_tokens), 0) AS cache_read_tokens,
            COALESCE(SUM(cache_write_tokens), 0) AS cache_write_tokens,
            COALESCE(SUM(reasoning_tokens), 0) AS reasoning_tokens,
            COALESCE(SUM(CASE WHEN priced = 1 THEN estimated_cost ELSE 0 END), 0) AS estimated_cost
            """;

    private final JdbcTemplate jdbc;

    public TokenUsageStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record UsageRecord(
            String tenantId,
            String source,
            boolean billable,
            String userId,
            String username,
            String orgId,
            String projectId,
            String taskId,
            String sessionId,
            String agentProfile,
            String providerId,
            String modelName,
            long inputTokens,
            long outputTokens,
            long cacheReadTokens,
            long cacheWriteTokens,
            long reasoningTokens,
            long totalTokens,
            BigDecimal inputUnitPrice,
            BigDecimal outputUnitPrice,
            BigDecimal cacheReadUnitPrice,
            BigDecimal cacheWriteUnitPrice,
            String currency,
            BigDecimal estimatedCost,
            boolean priced,
            String eventKey,
            LocalDateTime occurredAt) {
    }

    public record QueryFilter(
            LocalDateTime from,
            LocalDateTime to,
            String source,
            String userId,
            String orgId,
            String providerId,
            String model) {
    }

    public record Aggregate(
            long calls,
            long billableCalls,
            long unpricedCalls,
            long totalTokens,
            long inputTokens,
            long outputTokens,
            long cacheReadTokens,
            long cacheWriteTokens,
            long reasoningTokens,
            BigDecimal estimatedCost) {
    }

    public record GroupRow(String key, String label, Aggregate aggregate) {
    }

    public record UsageRow(
            long usageId,
            String tenantId,
            String source,
            boolean billable,
            String userId,
            String username,
            String orgId,
            String projectId,
            String taskId,
            String sessionId,
            String agentProfile,
            String providerId,
            String modelName,
            long inputTokens,
            long outputTokens,
            long cacheReadTokens,
            long cacheWriteTokens,
            long reasoningTokens,
            long totalTokens,
            BigDecimal inputUnitPrice,
            BigDecimal outputUnitPrice,
            BigDecimal cacheReadUnitPrice,
            BigDecimal cacheWriteUnitPrice,
            String currency,
            BigDecimal estimatedCost,
            boolean priced,
            String occurredAt,
            String createdAt) {
    }

    public record PageResult(List<UsageRow> items, long total) {
    }

    /** 插入一条明细；唯一键冲突返回 false，不抛出异常。 */
    public boolean insert(UsageRecord record) {
        try {
            jdbc.update(INSERT_SQL,
                    record.tenantId(),
                    record.source(),
                    record.billable() ? 1 : 0,
                    record.userId(),
                    nullToEmpty(record.username()),
                    record.orgId(),
                    record.projectId(),
                    record.taskId(),
                    record.sessionId(),
                    record.agentProfile(),
                    nullToEmpty(record.providerId()),
                    nullToEmpty(record.modelName()),
                    record.inputTokens(),
                    record.outputTokens(),
                    record.cacheReadTokens(),
                    record.cacheWriteTokens(),
                    record.reasoningTokens(),
                    record.totalTokens(),
                    record.inputUnitPrice(),
                    record.outputUnitPrice(),
                    record.cacheReadUnitPrice(),
                    record.cacheWriteUnitPrice(),
                    nullToEmpty(record.currency()),
                    record.estimatedCost(),
                    record.priced() ? 1 : 0,
                    record.eventKey(),
                    Timestamp.valueOf(record.occurredAt()));
            return true;
        } catch (DuplicateKeyException e) {
            return false;
        }
    }

    public Aggregate summary(String tenantId, QueryFilter filter) {
        List<Object> args = new ArrayList<>();
        String sql = "SELECT " + SUMMARY_COLUMNS + " FROM inloe_token_usage" + where(tenantId, filter, args);
        return jdbc.queryForObject(sql, (rs, rowNum) -> mapAggregate(rs), args.toArray());
    }

    public List<GroupRow> groups(String tenantId, QueryFilter filter, String groupBy) {
        GroupSpec spec = groupSpec(groupBy);
        List<Object> args = new ArrayList<>();
        String where = where(tenantId, filter, args);
        String order = "day".equals(groupBy) ? "group_key ASC" : "total_tokens DESC, group_key ASC";
        String sql = "SELECT " + spec.keyExpression() + " AS group_key, "
                + "MAX(" + spec.labelExpression() + ") AS group_label, "
                + SUMMARY_COLUMNS
                + " FROM inloe_token_usage" + where
                + " GROUP BY group_key ORDER BY " + order + " LIMIT 200";
        return jdbc.query(sql, (rs, rowNum) -> new GroupRow(
                rs.getString("group_key"),
                rs.getString("group_label"),
                mapAggregate(rs)), args.toArray());
    }

    public PageResult records(String tenantId, QueryFilter filter, int page, int size) {
        List<Object> args = new ArrayList<>();
        String where = where(tenantId, filter, args);
        Long total = jdbc.queryForObject(
                "SELECT COUNT(*) FROM inloe_token_usage" + where, Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(size);
        pageArgs.add((long) (page - 1) * size);
        List<UsageRow> items = jdbc.query(
                "SELECT * FROM inloe_token_usage" + where
                        + " ORDER BY occurred_at DESC, usage_id DESC LIMIT ? OFFSET ?",
                (rs, rowNum) -> mapUsageRow(rs), pageArgs.toArray());
        return new PageResult(items, total == null ? 0 : total);
    }

    private static String where(String tenantId, QueryFilter filter, List<Object> args) {
        StringBuilder sql = new StringBuilder(" WHERE tenant_id = ?");
        args.add(tenantId);
        sql.append(" AND occurred_at >= ? AND occurred_at < ?");
        args.add(Timestamp.valueOf(filter.from()));
        args.add(Timestamp.valueOf(filter.to()));
        appendEquals(sql, args, "source", filter.source());
        appendEquals(sql, args, "user_id", filter.userId());
        appendEquals(sql, args, "org_id", filter.orgId());
        appendEquals(sql, args, "provider_id", filter.providerId());
        appendEquals(sql, args, "model_name", filter.model());
        return sql.toString();
    }

    private static void appendEquals(StringBuilder sql, List<Object> args, String column, String value) {
        if (value != null && !value.isBlank()) {
            sql.append(" AND ").append(column).append(" = ?");
            args.add(value.trim());
        }
    }

    private static GroupSpec groupSpec(String groupBy) {
        return switch (groupBy) {
            case "user" -> new GroupSpec(
                    "COALESCE(NULLIF(user_id, ''), NULLIF(username, ''), 'unknown')",
                    "COALESCE(NULLIF(username, ''), NULLIF(user_id, ''), 'unknown')");
            case "org" -> new GroupSpec(
                    "COALESCE(NULLIF(org_id, ''), '未归属')",
                    "COALESCE(NULLIF(org_id, ''), '未归属')");
            case "provider" -> new GroupSpec(
                    "COALESCE(NULLIF(provider_id, ''), 'unknown')",
                    "COALESCE(NULLIF(provider_id, ''), 'unknown')");
            case "model" -> new GroupSpec(
                    "COALESCE(NULLIF(model_name, ''), 'unknown')",
                    "COALESCE(NULLIF(model_name, ''), 'unknown')");
            case "source" -> new GroupSpec("source", "source");
            default -> new GroupSpec(
                    "DATE_FORMAT(occurred_at, '%Y-%m-%d')",
                    "DATE_FORMAT(occurred_at, '%Y-%m-%d')");
        };
    }

    private static Aggregate mapAggregate(ResultSet rs) throws SQLException {
        return new Aggregate(
                rs.getLong("calls"),
                rs.getLong("billable_calls"),
                rs.getLong("unpriced_calls"),
                rs.getLong("total_tokens"),
                rs.getLong("input_tokens"),
                rs.getLong("output_tokens"),
                rs.getLong("cache_read_tokens"),
                rs.getLong("cache_write_tokens"),
                rs.getLong("reasoning_tokens"),
                zeroIfNull(rs.getBigDecimal("estimated_cost")));
    }

    private static UsageRow mapUsageRow(ResultSet rs) throws SQLException {
        Timestamp occurredAt = rs.getTimestamp("occurred_at");
        Timestamp createdAt = rs.getTimestamp("created_at");
        return new UsageRow(
                rs.getLong("usage_id"),
                rs.getString("tenant_id"),
                rs.getString("source"),
                rs.getBoolean("billable"),
                rs.getString("user_id"),
                rs.getString("username"),
                rs.getString("org_id"),
                rs.getString("project_id"),
                rs.getString("task_id"),
                rs.getString("session_id"),
                rs.getString("agent_profile"),
                rs.getString("provider_id"),
                rs.getString("model_name"),
                rs.getLong("input_tokens"),
                rs.getLong("output_tokens"),
                rs.getLong("cache_read_tokens"),
                rs.getLong("cache_write_tokens"),
                rs.getLong("reasoning_tokens"),
                rs.getLong("total_tokens"),
                rs.getBigDecimal("input_unit_price"),
                rs.getBigDecimal("output_unit_price"),
                rs.getBigDecimal("cache_read_unit_price"),
                rs.getBigDecimal("cache_write_unit_price"),
                rs.getString("currency"),
                rs.getBigDecimal("estimated_cost"),
                rs.getBoolean("priced"),
                occurredAt == null ? null : occurredAt.toLocalDateTime().toString(),
                createdAt == null ? null : createdAt.toLocalDateTime().toString());
    }

    private static BigDecimal zeroIfNull(BigDecimal value) {
        return value == null ? BigDecimal.ZERO.setScale(8, RoundingMode.HALF_UP) : value;
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private record GroupSpec(String keyExpression, String labelExpression) {
    }
}
