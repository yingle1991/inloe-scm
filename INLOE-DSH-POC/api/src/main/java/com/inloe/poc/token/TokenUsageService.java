package com.inloe.poc.token;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.model.ModelProviderStore;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;

/** Token 用量入账、估价与统计查询。 */
@Service
public class TokenUsageService {

    public static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private static final Set<String> INTERNAL_SOURCES = Set.of(
            "dsh_web", "gateway_task", "backend_job", "auto_memory", "model_test");
    private static final Set<String> USER_SOURCES = Set.of("dsh_web", "auto_memory");
    private static final Set<String> GROUP_BY = Set.of("day", "user", "org", "provider", "model", "source");
    private static final BigDecimal MILLION = new BigDecimal("1000000");
    private static final long MAX_TOKENS = 4_294_967_295L;
    private static final int MAX_BATCH = 500;

    private final TokenUsageStore usageStore;
    private final TokenPricingStore pricingStore;
    private final ModelProviderStore providerStore;

    public TokenUsageService(
            TokenUsageStore usageStore,
            TokenPricingStore pricingStore,
            ModelProviderStore providerStore) {
        this.usageStore = usageStore;
        this.pricingStore = pricingStore;
        this.providerStore = providerStore;
    }

    /** DSH Web 插件上报：用户与组织归属只取登录主体，忽略请求体中的身份字段。 */
    public TokenUsageDtos.IngestResult reportForUser(
            PilotUserPrincipal user, TokenUsageDtos.UsageBatchRequest request) {
        if (user == null || blank(user.tenantId()) || blank(user.userId())) {
            throw TokenUsageException.badRequest("缺少登录用户信息");
        }
        List<TokenUsageDtos.UsageEntry> items = requireItems(request);
        List<NormalizedUsage> normalized = new ArrayList<>(items.size());
        for (int i = 0; i < items.size(); i++) {
            TokenUsageDtos.UsageEntry item = items.get(i);
            if (item == null) {
                throw TokenUsageException.badRequest("第 " + (i + 1) + " 条用量记录不能为空");
            }
            String source = blank(item.source()) ? "dsh_web" : item.source().trim();
            if (!USER_SOURCES.contains(source)) {
                throw TokenUsageException.badRequest("用户上报来源仅支持 dsh_web 或 auto_memory");
            }
            normalized.add(normalize(
                    source, user.tenantId(), user.userId(), user.username(),
                    user.orgId(), user.projectId(), item, i));
        }
        return persist(normalized);
    }

    /** 网关或内部服务批量入账：租户与归属由调用方传入，受内部令牌保护。 */
    public TokenUsageDtos.IngestResult ingestInternal(TokenUsageDtos.UsageBatchRequest request) {
        List<TokenUsageDtos.UsageEntry> items = requireItems(request);
        List<NormalizedUsage> normalized = new ArrayList<>(items.size());
        for (int i = 0; i < items.size(); i++) {
            TokenUsageDtos.UsageEntry item = items.get(i);
            if (item == null) {
                throw TokenUsageException.badRequest("第 " + (i + 1) + " 条用量记录不能为空");
            }
            String source = trimmed(item.source());
            if (!INTERNAL_SOURCES.contains(source)) {
                throw TokenUsageException.badRequest("未知的用量来源：" + source);
            }
            String tenantId = trimmed(item.tenantId());
            if (tenantId.isEmpty() || tenantId.length() > 26) {
                throw TokenUsageException.badRequest("第 " + (i + 1) + " 条用量缺少合法租户");
            }
            normalized.add(normalize(
                    source, tenantId, item.userId(), item.username(),
                    item.orgId(), item.projectId(), item, i));
        }
        return persist(normalized);
    }

    /**
     * Java 后台模型调用直接入账：来源固定 backend_job，使用当前时间；
     * 无明确用户时归属到 system。
     */
    public TokenUsageDtos.IngestResult recordBackendUsage(
            String tenantId,
            PilotUserPrincipal user,
            String providerId,
            String model,
            long inputTokens,
            long outputTokens,
            long cacheReadTokens,
            long cacheWriteTokens,
            long reasoningTokens,
            String eventKey) {
        TokenUsageDtos.UsageEntry entry = new TokenUsageDtos.UsageEntry(
                "backend_job",
                tenantId,
                user == null ? null : user.userId(),
                user == null ? "system" : user.username(),
                user == null ? null : user.orgId(),
                user == null ? null : user.projectId(),
                null,
                null,
                null,
                providerId,
                model,
                inputTokens,
                outputTokens,
                cacheReadTokens,
                cacheWriteTokens,
                reasoningTokens,
                eventKey,
                null);
        return ingestInternal(new TokenUsageDtos.UsageBatchRequest(List.of(entry)));
    }

    /** 模型连接测试产生的 token，来源 model_test，仅统计不计费。 */
    public TokenUsageDtos.IngestResult recordTestUsage(
            String tenantId,
            String providerId,
            String model,
            long inputTokens,
            long outputTokens,
            long cacheReadTokens,
            long cacheWriteTokens,
            long reasoningTokens,
            String eventKey) {
        TokenUsageDtos.UsageEntry entry = new TokenUsageDtos.UsageEntry(
                "model_test",
                tenantId,
                null,
                "system",
                null,
                null,
                null,
                null,
                null,
                providerId,
                model,
                inputTokens,
                outputTokens,
                cacheReadTokens,
                cacheWriteTokens,
                reasoningTokens,
                eventKey,
                null);
        return ingestInternal(new TokenUsageDtos.UsageBatchRequest(List.of(entry)));
    }

    public List<Map<String, Object>> listPrices(String tenantId) {
        Map<String, TokenPricingStore.ModelPrice> prices = pricingStore.mapByModel(tenantId);
        Set<String> used = new LinkedHashSet<>();
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> provider : providerStore.list(tenantId)) {
            String providerId = text(provider.get("providerId"));
            String displayName = text(provider.get("displayName"));
            Object modelsValue = provider.get("models");
            if (modelsValue instanceof List<?> models) {
                for (Object modelValue : models) {
                    String modelName = text(modelValue);
                    if (modelName.isEmpty()) {
                        continue;
                    }
                    addPriceView(result, used, prices, providerId, displayName, modelName);
                }
            }
        }
        for (Map.Entry<String, TokenPricingStore.ModelPrice> entry : prices.entrySet()) {
            if (used.contains(entry.getKey())) {
                continue;
            }
            TokenPricingStore.ModelPrice price = entry.getValue();
            Map<String, Object> view = priceView(
                    price.providerId(), price.providerId(), price.modelName(), price);
            result.add(view);
        }
        return result;
    }

    public List<Map<String, Object>> savePrices(
            String tenantId, String actor, TokenUsageDtos.PriceBatchRequest request) {
        if (request == null || request.items() == null) {
            throw TokenUsageException.badRequest("请提交模型单价列表");
        }
        pricingStore.saveAll(tenantId, actor, request.items());
        return listPrices(tenantId);
    }

    public Map<String, Object> overview(String tenantId, TokenUsageDtos.UsageQuery query) {
        TokenUsageDtos.UsageQuery safeQuery = query == null
                ? new TokenUsageDtos.UsageQuery(null, null, null, null, null, null, null, null, null, null)
                : query;
        Window window = resolveWindow(safeQuery.from(), safeQuery.to());
        String groupBy = normalizeGroupBy(safeQuery.groupBy());
        TokenUsageStore.QueryFilter filter = new TokenUsageStore.QueryFilter(
                window.from(), window.to(),
                trimToNull(safeQuery.source()), trimToNull(safeQuery.userId()),
                trimToNull(safeQuery.orgId()), trimToNull(safeQuery.providerId()),
                trimToNull(safeQuery.model()));
        TokenUsageStore.Aggregate summary = usageStore.summary(tenantId, filter);
        List<Map<String, Object>> groups = new ArrayList<>();
        for (TokenUsageStore.GroupRow row : usageStore.groups(tenantId, filter, groupBy)) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("key", row.key());
            item.put("label", row.label());
            item.putAll(aggregateView(row.aggregate()));
            groups.add(item);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("from", window.from().toString());
        body.put("to", window.to().toString());
        body.put("groupBy", groupBy);
        body.put("currency", "CNY");
        body.put("summary", aggregateView(summary));
        body.put("groups", groups);
        return body;
    }

    public Map<String, Object> records(String tenantId, TokenUsageDtos.UsageQuery query) {
        TokenUsageDtos.UsageQuery safeQuery = query == null
                ? new TokenUsageDtos.UsageQuery(null, null, null, null, null, null, null, null, null, null)
                : query;
        Window window = resolveWindow(safeQuery.from(), safeQuery.to());
        int page = safeQuery.page() == null ? 1 : safeQuery.page();
        int size = safeQuery.size() == null ? 50 : safeQuery.size();
        if (page < 1) {
            throw TokenUsageException.badRequest("page 必须大于等于 1");
        }
        if (size < 1 || size > 200) {
            throw TokenUsageException.badRequest("size 必须在 1 到 200 之间");
        }
        TokenUsageStore.QueryFilter filter = new TokenUsageStore.QueryFilter(
                window.from(), window.to(),
                trimToNull(safeQuery.source()), trimToNull(safeQuery.userId()),
                trimToNull(safeQuery.orgId()), trimToNull(safeQuery.providerId()),
                trimToNull(safeQuery.model()));
        TokenUsageStore.PageResult pageResult = usageStore.records(tenantId, filter, page, size);
        List<Map<String, Object>> items = new ArrayList<>(pageResult.items().size());
        for (TokenUsageStore.UsageRow row : pageResult.items()) {
            items.add(recordView(row));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", items);
        body.put("total", pageResult.total());
        body.put("page", page);
        body.put("size", size);
        return body;
    }

    private TokenUsageDtos.IngestResult persist(List<NormalizedUsage> normalized) {
        Map<String, Map<String, TokenPricingStore.ModelPrice>> pricesByTenant = new LinkedHashMap<>();
        int inserted = 0;
        for (NormalizedUsage usage : normalized) {
            Map<String, TokenPricingStore.ModelPrice> prices = pricesByTenant.computeIfAbsent(
                    usage.tenantId(), pricingStore::mapByModel);
            TokenUsageStore.UsageRecord record = toRecord(usage, prices);
            if (usageStore.insert(record)) {
                inserted++;
            }
        }
        return new TokenUsageDtos.IngestResult(
                normalized.size(), inserted, normalized.size() - inserted);
    }

    private static TokenUsageStore.UsageRecord toRecord(
            NormalizedUsage usage, Map<String, TokenPricingStore.ModelPrice> prices) {
        boolean billable = !"model_test".equals(usage.source());
        TokenPricingStore.ModelPrice price = billable
                ? prices.get(TokenPricingStore.key(usage.providerId(), usage.modelName()))
                : null;
        boolean priced = price != null;
        BigDecimal inputPrice = price == null ? null : price.inputPricePerMillion();
        BigDecimal outputPrice = price == null ? null : price.outputPricePerMillion();
        BigDecimal cacheReadPrice = price == null ? null : price.cacheReadPricePerMillion();
        BigDecimal cacheWritePrice = price == null ? null : price.cacheWritePricePerMillion();
        String currency = price == null ? "CNY" : price.currency();
        BigDecimal estimatedCost = price == null ? null : calculateCost(
                usage.inputTokens(), usage.outputTokens(), usage.cacheReadTokens(), usage.cacheWriteTokens(),
                inputPrice, outputPrice, cacheReadPrice, cacheWritePrice);
        return new TokenUsageStore.UsageRecord(
                usage.tenantId(), usage.source(), billable,
                usage.userId(), usage.username(), usage.orgId(), usage.projectId(),
                usage.taskId(), usage.sessionId(), usage.agentProfile(),
                usage.providerId(), usage.modelName(),
                usage.inputTokens(), usage.outputTokens(), usage.cacheReadTokens(), usage.cacheWriteTokens(),
                usage.reasoningTokens(), usage.totalTokens(),
                inputPrice, outputPrice, cacheReadPrice, cacheWritePrice,
                currency, estimatedCost, priced, usage.eventKey(), usage.occurredAt());
    }

    private static NormalizedUsage normalize(
            String source,
            String tenantId,
            String userId,
            String username,
            String orgId,
            String projectId,
            TokenUsageDtos.UsageEntry item,
            int index) {
        long input = tokenCount(item.inputTokens(), "输入 token", index);
        long output = tokenCount(item.outputTokens(), "输出 token", index);
        long cacheRead = tokenCount(item.cacheReadTokens(), "缓存读取 token", index);
        long cacheWrite = tokenCount(item.cacheWriteTokens(), "缓存写入 token", index);
        long reasoning = tokenCount(item.reasoningTokens(), "思考 token", index);
        long total = input + output + cacheRead + cacheWrite;
        if (total > MAX_TOKENS) {
            throw TokenUsageException.badRequest("第 " + (index + 1) + " 条用量 token 总数超出范围");
        }
        String providerId = field(item.providerId(), 32, "服务商标识", index, false);
        String modelName = field(item.model(), 128, "模型名称", index, false);
        String taskId = field(item.taskId(), 64, "任务 ID", index, true);
        String sessionId = field(item.sessionId(), 128, "会话 ID", index, true);
        LocalDateTime occurredAt = parseOccurredAt(item.occurredAt());
        NormalizedUsage usage = new NormalizedUsage(
                tenantId, source, field(userId, 64, "用户 ID", index, true),
                field(username, 64, "用户名", index, true),
                field(orgId, 32, "组织 ID", index, true),
                field(projectId, 32, "项目 ID", index, true),
                taskId, sessionId,
                field(item.agentProfile(), 64, "智能体标识", index, true),
                providerId, modelName,
                input, output, cacheRead, cacheWrite, reasoning, total,
                occurredAt, "");
        String rawKey = trimToNull(item.eventKey());
        if (rawKey == null) {
            rawKey = String.join("|",
                    usage.tenantId(), usage.source(),
                    usage.taskId() == null ? "" : usage.taskId(),
                    usage.sessionId() == null ? "" : usage.sessionId(),
                    usage.occurredAt().toString(),
                    usage.providerId(), usage.modelName(),
                    String.valueOf(input), String.valueOf(output),
                    String.valueOf(cacheRead), String.valueOf(cacheWrite),
                    String.valueOf(reasoning), String.valueOf(index));
        } else if (rawKey.length() > 512) {
            throw TokenUsageException.badRequest("第 " + (index + 1) + " 条用量 eventKey 过长");
        }
        String eventKey = sha256Hex(usage.tenantId() + "|" + usage.source() + "|" + rawKey);
        return usage.withEventKey(eventKey);
    }

    private static long tokenCount(Long raw, String label, int index) {
        if (raw == null) {
            return 0;
        }
        if (raw < 0) {
            throw TokenUsageException.badRequest("第 " + (index + 1) + " 条用量" + label + "不能为负数");
        }
        if (raw > MAX_TOKENS) {
            throw TokenUsageException.badRequest("第 " + (index + 1) + " 条用量" + label + "超出范围");
        }
        return raw;
    }

    private static String field(
            String raw, int maxLength, String label, int index, boolean nullable) {
        String value = trimmed(raw);
        if (value.isEmpty()) {
            return nullable ? null : "";
        }
        if (value.length() > maxLength) {
            throw TokenUsageException.badRequest("第 " + (index + 1) + " 条用量" + label + "过长");
        }
        return value;
    }

    private static LocalDateTime parseOccurredAt(String raw) {
        String value = trimmed(raw);
        if (value.isEmpty()) {
            LocalDateTime now = LocalDateTime.now(ZONE);
            return now.withNano((now.getNano() / 1_000_000) * 1_000_000);
        }
        try {
            return OffsetDateTime.parse(value).atZoneSameInstant(ZONE).toLocalDateTime();
        } catch (DateTimeParseException ignored) {
            // 继续尝试无时区格式
        }
        try {
            if (value.length() == 10) {
                return LocalDate.parse(value).atStartOfDay();
            }
            return LocalDateTime.parse(value);
        } catch (DateTimeParseException e) {
            throw TokenUsageException.badRequest("occurredAt 时间格式无效：" + value);
        }
    }

    private static BigDecimal calculateCost(
            long input,
            long output,
            long cacheRead,
            long cacheWrite,
            BigDecimal inputPrice,
            BigDecimal outputPrice,
            BigDecimal cacheReadPrice,
            BigDecimal cacheWritePrice) {
        BigDecimal numerator = BigDecimal.valueOf(input).multiply(inputPrice)
                .add(BigDecimal.valueOf(output).multiply(outputPrice))
                .add(BigDecimal.valueOf(cacheRead).multiply(cacheReadPrice))
                .add(BigDecimal.valueOf(cacheWrite).multiply(cacheWritePrice));
        return numerator.divide(MILLION, 8, RoundingMode.HALF_UP);
    }

    private static List<TokenUsageDtos.UsageEntry> requireItems(TokenUsageDtos.UsageBatchRequest request) {
        if (request == null || request.items() == null || request.items().isEmpty()) {
            throw TokenUsageException.badRequest("用量记录列表不能为空");
        }
        if (request.items().size() > MAX_BATCH) {
            throw TokenUsageException.badRequest("单次最多上报 " + MAX_BATCH + " 条用量记录");
        }
        return request.items();
    }

    private static String normalizeGroupBy(String raw) {
        String value = trimmed(raw);
        if (value.isEmpty()) {
            return "day";
        }
        if (!GROUP_BY.contains(value)) {
            throw TokenUsageException.badRequest("groupBy 只支持 day/user/org/provider/model/source");
        }
        return value;
    }

    private static Window resolveWindow(String fromRaw, String toRaw) {
        LocalDateTime to = trimmed(toRaw).isEmpty()
                ? LocalDate.now(ZONE).plusDays(1).atStartOfDay()
                : parseToExclusive(toRaw);
        LocalDateTime from = trimmed(fromRaw).isEmpty()
                ? to.minusDays(7)
                : parseFrom(fromRaw);
        if (!from.isBefore(to)) {
            throw TokenUsageException.badRequest("from 必须早于 to");
        }
        if (Duration.between(from, to).compareTo(Duration.ofDays(367)) > 0) {
            throw TokenUsageException.badRequest("查询时间范围不能超过 366 天");
        }
        return new Window(from, to);
    }

    private static LocalDateTime parseFrom(String raw) {
        String value = raw.trim();
        if (value.length() == 10) {
            try {
                return LocalDate.parse(value).atStartOfDay();
            } catch (DateTimeParseException e) {
                throw TokenUsageException.badRequest("from 时间格式无效：" + value);
            }
        }
        return parseDateTime(value, "from");
    }

    private static LocalDateTime parseToExclusive(String raw) {
        String value = raw.trim();
        if (value.length() == 10) {
            try {
                return LocalDate.parse(value).plusDays(1).atStartOfDay();
            } catch (DateTimeParseException e) {
                throw TokenUsageException.badRequest("to 时间格式无效：" + value);
            }
        }
        return parseDateTime(value, "to");
    }

    private static LocalDateTime parseDateTime(String value, String name) {
        try {
            return OffsetDateTime.parse(value).atZoneSameInstant(ZONE).toLocalDateTime();
        } catch (DateTimeParseException ignored) {
            // 继续尝试本地时间
        }
        try {
            return LocalDateTime.parse(value);
        } catch (DateTimeParseException e) {
            throw TokenUsageException.badRequest(name + " 时间格式无效：" + value);
        }
    }

    private static void addPriceView(
            List<Map<String, Object>> result,
            Set<String> used,
            Map<String, TokenPricingStore.ModelPrice> prices,
            String providerId,
            String displayName,
            String modelName) {
        String key = TokenPricingStore.key(providerId, modelName);
        if (!used.add(key)) {
            return;
        }
        result.add(priceView(providerId, displayName, modelName, prices.get(key)));
    }

    private static Map<String, Object> priceView(
            String providerId,
            String displayName,
            String modelName,
            TokenPricingStore.ModelPrice price) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("providerId", providerId);
        view.put("providerDisplayName", displayName == null || displayName.isBlank() ? providerId : displayName);
        view.put("modelName", modelName);
        view.put("inputPricePerMillion", price == null ? BigDecimal.ZERO : price.inputPricePerMillion());
        view.put("outputPricePerMillion", price == null ? BigDecimal.ZERO : price.outputPricePerMillion());
        view.put("cacheReadPricePerMillion", price == null ? BigDecimal.ZERO : price.cacheReadPricePerMillion());
        view.put("cacheWritePricePerMillion", price == null ? BigDecimal.ZERO : price.cacheWritePricePerMillion());
        view.put("currency", price == null ? "CNY" : price.currency());
        view.put("configured", price != null);
        view.put("updatedBy", price == null ? null : price.updatedBy());
        view.put("updatedAt", price == null ? null : price.updatedAt());
        return view;
    }

    private static Map<String, Object> aggregateView(TokenUsageStore.Aggregate aggregate) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("calls", aggregate.calls());
        view.put("billableCalls", aggregate.billableCalls());
        view.put("unpricedCalls", aggregate.unpricedCalls());
        view.put("totalTokens", aggregate.totalTokens());
        view.put("inputTokens", aggregate.inputTokens());
        view.put("outputTokens", aggregate.outputTokens());
        view.put("cacheReadTokens", aggregate.cacheReadTokens());
        view.put("cacheWriteTokens", aggregate.cacheWriteTokens());
        view.put("reasoningTokens", aggregate.reasoningTokens());
        view.put("estimatedCost", aggregate.estimatedCost());
        return view;
    }

    private static Map<String, Object> recordView(TokenUsageStore.UsageRow row) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("usageId", row.usageId());
        view.put("tenantId", row.tenantId());
        view.put("source", row.source());
        view.put("billable", row.billable());
        view.put("userId", row.userId());
        view.put("username", row.username());
        view.put("orgId", row.orgId());
        view.put("projectId", row.projectId());
        view.put("taskId", row.taskId());
        view.put("sessionId", row.sessionId());
        view.put("agentProfile", row.agentProfile());
        view.put("providerId", row.providerId());
        view.put("modelName", row.modelName());
        view.put("inputTokens", row.inputTokens());
        view.put("outputTokens", row.outputTokens());
        view.put("cacheReadTokens", row.cacheReadTokens());
        view.put("cacheWriteTokens", row.cacheWriteTokens());
        view.put("reasoningTokens", row.reasoningTokens());
        view.put("totalTokens", row.totalTokens());
        view.put("inputUnitPrice", row.inputUnitPrice());
        view.put("outputUnitPrice", row.outputUnitPrice());
        view.put("cacheReadUnitPrice", row.cacheReadUnitPrice());
        view.put("cacheWriteUnitPrice", row.cacheWriteUnitPrice());
        view.put("currency", row.currency());
        view.put("estimatedCost", row.estimatedCost());
        view.put("priced", row.priced());
        view.put("occurredAt", row.occurredAt());
        view.put("createdAt", row.createdAt());
        return view;
    }

    private static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private static String trimmed(String value) {
        return value == null ? "" : value.trim();
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static String trimToNull(String value) {
        return blank(value) ? null : value.trim();
    }

    private record NormalizedUsage(
            String tenantId,
            String source,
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
            LocalDateTime occurredAt,
            String eventKey) {
        NormalizedUsage withEventKey(String key) {
            return new NormalizedUsage(
                    tenantId, source, userId, username, orgId, projectId, taskId, sessionId,
                    agentProfile, providerId, modelName, inputTokens, outputTokens,
                    cacheReadTokens, cacheWriteTokens, reasoningTokens, totalTokens,
                    occurredAt, key);
        }
    }

    private record Window(LocalDateTime from, LocalDateTime to) {
    }
}
