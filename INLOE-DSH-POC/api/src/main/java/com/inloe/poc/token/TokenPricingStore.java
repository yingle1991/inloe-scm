package com.inloe.poc.token;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** 模型 token 单价配置：按租户 + 服务商 + 模型维护，单位元/百万 token。 */
@Repository
public class TokenPricingStore {

    private static final BigDecimal MAX_PRICE = new BigDecimal("1000000");
    private static final Pattern CURRENCY = Pattern.compile("[A-Z]{3,8}");

    private final JdbcTemplate jdbc;

    public TokenPricingStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record ModelPrice(
            String providerId,
            String modelName,
            BigDecimal inputPricePerMillion,
            BigDecimal outputPricePerMillion,
            BigDecimal cacheReadPricePerMillion,
            BigDecimal cacheWritePricePerMillion,
            String currency,
            String updatedBy,
            String updatedAt) {
    }

    public Optional<ModelPrice> find(String tenantId, String providerId, String modelName) {
        List<ModelPrice> rows = jdbc.query(
                "SELECT * FROM inloe_model_price WHERE tenant_id = ? AND provider_id = ? AND model_name = ?",
                (rs, i) -> map(rs), tenantId, providerId, modelName);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public List<ModelPrice> list(String tenantId) {
        return jdbc.query(
                "SELECT * FROM inloe_model_price WHERE tenant_id = ? ORDER BY provider_id, model_name",
                (rs, i) -> map(rs), tenantId);
    }

    public Map<String, ModelPrice> mapByModel(String tenantId) {
        Map<String, ModelPrice> result = new LinkedHashMap<>();
        for (ModelPrice price : list(tenantId)) {
            result.put(key(price.providerId(), price.modelName()), price);
        }
        return result;
    }

    @Transactional
    public void saveAll(String tenantId, String actor, List<TokenUsageDtos.PriceItem> items) {
        if (items == null || items.isEmpty()) {
            throw TokenUsageException.badRequest("请至少提交一条模型单价");
        }
        if (items.size() > 200) {
            throw TokenUsageException.badRequest("单次最多保存 200 条模型单价");
        }
        Map<String, NormalizedPrice> normalized = new LinkedHashMap<>();
        for (TokenUsageDtos.PriceItem item : items) {
            NormalizedPrice price = normalize(item);
            normalized.put(key(price.providerId(), price.modelName()), price);
        }
        for (NormalizedPrice price : normalized.values()) {
            jdbc.update("""
                    INSERT INTO inloe_model_price (tenant_id, provider_id, model_name,
                      input_price_per_million, output_price_per_million,
                      cache_read_price_per_million, cache_write_price_per_million,
                      currency, created_by, updated_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON DUPLICATE KEY UPDATE
                      input_price_per_million = VALUES(input_price_per_million),
                      output_price_per_million = VALUES(output_price_per_million),
                      cache_read_price_per_million = VALUES(cache_read_price_per_million),
                      cache_write_price_per_million = VALUES(cache_write_price_per_million),
                      currency = VALUES(currency),
                      updated_by = VALUES(updated_by),
                      updated_at = CURRENT_TIMESTAMP(3)
                    """, tenantId, price.providerId(), price.modelName(),
                    price.input(), price.output(), price.cacheRead(), price.cacheWrite(),
                    price.currency(), actor == null ? "" : actor, actor == null ? "" : actor);
        }
    }

    private static NormalizedPrice normalize(TokenUsageDtos.PriceItem item) {
        if (item == null) {
            throw TokenUsageException.badRequest("模型单价条目不能为空");
        }
        String providerId = trim(item.providerId());
        if (providerId.isEmpty() || providerId.length() > 32) {
            throw TokenUsageException.badRequest("服务商标识不能为空且不超过 32 位");
        }
        String modelName = trim(item.modelName());
        if (modelName.isEmpty() || modelName.length() > 128) {
            throw TokenUsageException.badRequest("模型名称不能为空且不超过 128 位");
        }
        String currency = trim(item.currency());
        if (currency.isEmpty()) {
            currency = "CNY";
        } else {
            currency = currency.toUpperCase(Locale.ROOT);
            if (!CURRENCY.matcher(currency).matches()) {
                throw TokenUsageException.badRequest("币种格式应为 3-8 位字母，如 CNY");
            }
        }
        return new NormalizedPrice(
                providerId,
                modelName,
                price(item.inputPricePerMillion(), "输入单价"),
                price(item.outputPricePerMillion(), "输出单价"),
                price(item.cacheReadPricePerMillion(), "缓存读取单价"),
                price(item.cacheWritePricePerMillion(), "缓存写入单价"),
                currency);
    }

    private static BigDecimal price(BigDecimal value, String label) {
        if (value == null) {
            return BigDecimal.ZERO.setScale(6, RoundingMode.HALF_UP);
        }
        if (value.signum() < 0) {
            throw TokenUsageException.badRequest(label + "不能为负数");
        }
        if (value.compareTo(MAX_PRICE) > 0) {
            throw TokenUsageException.badRequest(label + "不能超过 " + MAX_PRICE.toPlainString());
        }
        return value.setScale(6, RoundingMode.HALF_UP);
    }

    private static ModelPrice map(ResultSet rs) throws SQLException {
        Timestamp updatedAt = rs.getTimestamp("updated_at");
        return new ModelPrice(
                rs.getString("provider_id"),
                rs.getString("model_name"),
                zeroIfNull(rs.getBigDecimal("input_price_per_million")),
                zeroIfNull(rs.getBigDecimal("output_price_per_million")),
                zeroIfNull(rs.getBigDecimal("cache_read_price_per_million")),
                zeroIfNull(rs.getBigDecimal("cache_write_price_per_million")),
                rs.getString("currency"),
                rs.getString("updated_by"),
                updatedAt == null ? null : updatedAt.toInstant().toString());
    }

    private static BigDecimal zeroIfNull(BigDecimal value) {
        return value == null ? BigDecimal.ZERO.setScale(6, RoundingMode.HALF_UP) : value;
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }

    static String key(String providerId, String modelName) {
        return (trim(providerId) + "\u0000" + trim(modelName)).toLowerCase(Locale.ROOT);
    }

    private record NormalizedPrice(
            String providerId,
            String modelName,
            BigDecimal input,
            BigDecimal output,
            BigDecimal cacheRead,
            BigDecimal cacheWrite,
            String currency) {
    }
}
