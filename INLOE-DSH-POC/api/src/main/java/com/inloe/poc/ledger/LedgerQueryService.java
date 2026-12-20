package com.inloe.poc.ledger;

import com.inloe.poc.bid.tools.BidToolException;
import com.inloe.poc.datahub.DatahubErrors;
import com.inloe.poc.datahub.DatahubQueryService;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

/** 履约台账兼容适配器：将 LedgerQuery 转为 ledger_contract 数据集查询并保持原返回结构。 */
@Service
public class LedgerQueryService {

    public static final String DATASET = "ledger_contract";
    private static final List<String> SUMMARY_METRICS = List.of(
            "totalAmountSum", "receivedAmountSum", "paidAmountSum");

    private final DatahubQueryService datahub;

    public LedgerQueryService(DatahubQueryService datahub) {
        this.datahub = datahub;
    }

    public Map<String, Object> query(String tenantId, String taskId, List<String> kbScopeIds,
            LedgerQuery query) {
        try {
            Map<String, Object> detail = datahub.query(tenantId, taskId, kbScopeIds,
                    detailParams(query));
            Map<String, Object> grouped = datahub.query(tenantId, taskId, kbScopeIds,
                    statusParams(query));
            return toLegacyResult(query, detail, grouped);
        } catch (BidToolException e) {
            throw translate(e);
        } catch (DataAccessException e) {
            throw unavailable();
        }
    }

    private static RuntimeException translate(BidToolException e) {
        if (DatahubErrors.FORBIDDEN.equals(e.code())) {
            return e;
        }
        if (DatahubErrors.INVALID.equals(e.code())) {
            return BidToolException.badParam(e.getMessage());
        }
        if (DatahubErrors.UNAVAILABLE.equals(e.code()) || DatahubErrors.TIMEOUT.equals(e.code())) {
            return unavailable();
        }
        return e;
    }

    private static BidToolException unavailable() {
        return new BidToolException(503, LedgerQueryTool.UNAVAILABLE,
                "履约台账查询暂不可用，请确认台账数据表已初始化");
    }

    private static Map<String, Object> detailParams(LedgerQuery query) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("dataset", DATASET);
        params.put("filters", filters(query));
        params.put("metrics", SUMMARY_METRICS);
        params.put("sort", List.of(sort(query.sortBy(), query.sortOrder())));
        params.put("limit", query.limit());
        params.put("offset", query.offset());
        return params;
    }

    private static Map<String, Object> statusParams(LedgerQuery query) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("dataset", DATASET);
        params.put("filters", filters(query));
        params.put("groupBy", List.of("contractStatus"));
        params.put("metrics", List.of("totalCount"));
        params.put("sort", List.of(sort("totalCount", "desc")));
        params.put("limit", 100);
        params.put("offset", 0);
        return params;
    }

    private static Map<String, Object> filters(LedgerQuery query) {
        Map<String, Object> filters = new LinkedHashMap<>();
        filters.put("company", condition("eq", query.company()));
        if (!query.statuses().isEmpty()) {
            filters.put("contractStatus", condition("in", query.statuses()));
        }
        if (query.signingType() != null) {
            filters.put("signingType", condition("eq", query.signingType()));
        }
        if (query.incomeExpenseType() != null) {
            filters.put("incomeExpenseType", condition("eq", query.incomeExpenseType()));
        }
        if (query.openClosedType() != null) {
            filters.put("openClosedType", condition("eq", query.openClosedType()));
        }
        if (query.relatedTransaction() != null) {
            filters.put("relatedTransaction", condition("eq", query.relatedTransaction()));
        }
        if (query.handler() != null) {
            filters.put("handler", condition("eq", query.handler()));
        }
        if (query.counterparty() != null) {
            filters.put("counterpartyName", condition("contains", query.counterparty()));
        }
        if (query.category() != null) {
            filters.put("category", condition("contains", query.category()));
        }
        if (query.keyword() != null) {
            filters.put("keyword", condition("contains", query.keyword()));
        }
        addRange(filters, "totalAmount", query.minTotalAmount(), query.maxTotalAmount());
        addRange(filters, "executionStartDate",
                query.startDateFrom() == null ? null : query.startDateFrom().toString(),
                query.startDateTo() == null ? null : query.startDateTo().toString());
        addRange(filters, "executionEndDate",
                query.endDateFrom() == null ? null : query.endDateFrom().toString(),
                query.endDateTo() == null ? null : query.endDateTo().toString());
        return filters;
    }

    private static void addRange(Map<String, Object> filters, String field,
            Object lower, Object upper) {
        if (lower != null && upper != null) {
            filters.put(field, condition("between", List.of(lower, upper)));
        } else if (lower != null) {
            filters.put(field, condition("gte", lower));
        } else if (upper != null) {
            filters.put(field, condition("lte", upper));
        }
    }

    private static Map<String, Object> condition(String op, Object value) {
        Map<String, Object> condition = new LinkedHashMap<>();
        condition.put("op", op);
        condition.put("value", value);
        return condition;
    }

    private static Map<String, Object> sort(String field, String order) {
        Map<String, Object> sort = new LinkedHashMap<>();
        sort.put("field", field);
        sort.put("order", order);
        return sort;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> toLegacyResult(LedgerQuery query,
            Map<String, Object> detail, Map<String, Object> grouped) {
        Map<String, Object> detailSummary = detail.get("summary") instanceof Map<?, ?> map
                ? (Map<String, Object>) map : Map.of();
        List<Map<String, Object>> statusCounts = new ArrayList<>();
        Object groups = grouped.get("groups");
        if (groups instanceof List<?> list) {
            for (Object item : list) {
                if (!(item instanceof Map<?, ?> group)) continue;
                Object status = group.get("contractStatus");
                Object count = group.get("totalCount");
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("status", status == null ? "未填写" : String.valueOf(status));
                entry.put("count", count instanceof Number number ? number.longValue() : 0L);
                statusCounts.add(entry);
            }
        }

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("totalCount", detailSummary.getOrDefault("totalCount", 0L));
        summary.put("totalAmountSum", detailSummary.getOrDefault("totalAmountSum", BigDecimal.ZERO));
        summary.put("receivedAmountSum", detailSummary.getOrDefault("receivedAmountSum", BigDecimal.ZERO));
        summary.put("paidAmountSum", detailSummary.getOrDefault("paidAmountSum", BigDecimal.ZERO));
        summary.put("statusCounts", statusCounts);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("source", "inloe-ledger");
        result.put("total", detail.get("total"));
        result.put("returned", detail.get("returned"));
        result.put("offset", query.offset());
        result.put("limit", query.limit());
        result.put("summary", summary);
        result.put("rows", detail.getOrDefault("rows", List.of()));
        return result;
    }
}
