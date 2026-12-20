package com.inloe.poc.ledger;

import com.inloe.poc.bid.tools.BidToolException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** 自有履约台账只读查询的结构化条件（不含任何 SQL 片段）。 */
public record LedgerQuery(
        String company,
        List<String> statuses,
        String keyword,
        String handler,
        String counterparty,
        String category,
        String signingType,
        String incomeExpenseType,
        String openClosedType,
        Boolean relatedTransaction,
        BigDecimal minTotalAmount,
        BigDecimal maxTotalAmount,
        LocalDate startDateFrom,
        LocalDate startDateTo,
        LocalDate endDateFrom,
        LocalDate endDateTo,
        String sortBy,
        String sortOrder,
        int limit,
        int offset) {

    public static final List<String> COMPANIES = List.of("信息公司", "数科");
    public static final List<String> STATUSES = List.of(
            "履约中", "履约完成", "履约延期", "履约延期完成", "履约未开始", "已签署", "已解除");
    public static final List<String> SIGNING_TYPES = List.of(
            "采购及采购框架", "销售合同", "销售框架", "非采非销");
    public static final List<String> INCOME_EXPENSE_TYPES = List.of("不涉及", "支出", "收入");
    public static final List<String> OPEN_CLOSED_TYPES = List.of("开口合同", "闭口合同");
    public static final List<String> SORT_FIELDS = List.of(
            "contractNo", "totalAmount", "executionStartDate", "executionEndDate",
            "createdDate", "contractStatus");
    public static final List<String> SORT_ORDERS = List.of("asc", "desc");
    public static final int DEFAULT_LIMIT = 20;
    public static final int MAX_LIMIT = 100;
    public static final int MAX_OFFSET = 10_000;

    public LedgerQuery {
        statuses = statuses == null ? List.of() : List.copyOf(statuses);
    }

    public static LedgerQuery from(Map<String, Object> params) {
        Map<String, Object> input = params == null ? Map.of() : params;

        String company = text(input, "company");
        if (company == null) {
            throw BidToolException.badParam("inloe_ledger_query.company 必填");
        }
        requireIn("company", company, COMPANIES);

        List<String> statuses = parseStatuses(text(input, "status"));
        String signingType = optionalEnum(input, "signingType", SIGNING_TYPES);
        String incomeExpenseType = optionalEnum(input, "incomeExpenseType", INCOME_EXPENSE_TYPES);
        String openClosedType = optionalEnum(input, "openClosedType", OPEN_CLOSED_TYPES);

        Boolean relatedTransaction = null;
        Object related = input.get("relatedTransaction");
        if (related != null) {
            if (!(related instanceof Boolean b)) {
                throw BidToolException.badParam("inloe_ledger_query.relatedTransaction 应为布尔值");
            }
            relatedTransaction = b;
        }

        BigDecimal minTotalAmount = decimal(input, "minTotalAmount");
        BigDecimal maxTotalAmount = decimal(input, "maxTotalAmount");
        if (minTotalAmount != null && maxTotalAmount != null && minTotalAmount.compareTo(maxTotalAmount) > 0) {
            throw BidToolException.badParam("inloe_ledger_query.minTotalAmount 不能大于 maxTotalAmount");
        }

        LocalDate startDateFrom = date(input, "startDateFrom");
        LocalDate startDateTo = date(input, "startDateTo");
        LocalDate endDateFrom = date(input, "endDateFrom");
        LocalDate endDateTo = date(input, "endDateTo");
        requireDateRange("startDateFrom", startDateFrom, startDateTo);
        requireDateRange("endDateFrom", endDateFrom, endDateTo);

        String sortBy = text(input, "sortBy");
        if (sortBy == null) {
            sortBy = "contractNo";
        } else {
            requireIn("sortBy", sortBy, SORT_FIELDS);
        }
        String sortOrder = text(input, "sortOrder");
        if (sortOrder == null) {
            sortOrder = "asc";
        } else {
            requireIn("sortOrder", sortOrder, SORT_ORDERS);
        }

        int limit = intValue(input, "limit", DEFAULT_LIMIT);
        if (limit < 1 || limit > MAX_LIMIT) {
            throw BidToolException.badParam("inloe_ledger_query.limit 取值范围 1.." + MAX_LIMIT);
        }
        int offset = intValue(input, "offset", 0);
        if (offset < 0 || offset > MAX_OFFSET) {
            throw BidToolException.badParam("inloe_ledger_query.offset 取值范围 0.." + MAX_OFFSET);
        }

        return new LedgerQuery(company, statuses, text(input, "keyword"), text(input, "handler"),
                text(input, "counterparty"), text(input, "category"), signingType,
                incomeExpenseType, openClosedType, relatedTransaction,
                minTotalAmount, maxTotalAmount, startDateFrom, startDateTo, endDateFrom, endDateTo,
                sortBy, sortOrder, limit, offset);
    }

    /** 仅返回本次生效的筛选字段名，供审计使用（不记录筛选值）。 */
    public List<String> activeFilterKeys() {
        LinkedHashSet<String> keys = new LinkedHashSet<>();
        keys.add("company");
        if (!statuses.isEmpty()) keys.add("status");
        if (keyword != null) keys.add("keyword");
        if (handler != null) keys.add("handler");
        if (counterparty != null) keys.add("counterparty");
        if (category != null) keys.add("category");
        if (signingType != null) keys.add("signingType");
        if (incomeExpenseType != null) keys.add("incomeExpenseType");
        if (openClosedType != null) keys.add("openClosedType");
        if (relatedTransaction != null) keys.add("relatedTransaction");
        if (minTotalAmount != null) keys.add("minTotalAmount");
        if (maxTotalAmount != null) keys.add("maxTotalAmount");
        if (startDateFrom != null) keys.add("startDateFrom");
        if (startDateTo != null) keys.add("startDateTo");
        if (endDateFrom != null) keys.add("endDateFrom");
        if (endDateTo != null) keys.add("endDateTo");
        keys.add("sortBy");
        keys.add("sortOrder");
        keys.add("limit");
        keys.add("offset");
        return List.copyOf(keys);
    }

    private static List<String> parseStatuses(String raw) {
        if (raw == null) return List.of();
        LinkedHashSet<String> statuses = new LinkedHashSet<>();
        for (String part : raw.split("[,，、\\s]+")) {
            String value = part.trim();
            if (value.isEmpty()) continue;
            requireIn("status", value, STATUSES);
            statuses.add(value);
        }
        return List.copyOf(statuses);
    }

    private static String optionalEnum(Map<String, Object> input, String name, List<String> allowed) {
        String value = text(input, name);
        if (value != null) requireIn(name, value, allowed);
        return value;
    }

    private static void requireIn(String name, String value, List<String> allowed) {
        if (!allowed.contains(value)) {
            throw BidToolException.badParam("inloe_ledger_query." + name + " 取值不在枚举内："
                    + value + "（可选：" + String.join("、", allowed) + "）");
        }
    }

    private static String text(Map<String, Object> input, String name) {
        Object raw = input.get(name);
        if (raw == null) return null;
        if (!(raw instanceof String s)) {
            throw BidToolException.badParam("inloe_ledger_query." + name + " 应为字符串");
        }
        String value = s.trim();
        return value.isEmpty() ? null : value;
    }

    private static BigDecimal decimal(Map<String, Object> input, String name) {
        Object raw = input.get(name);
        if (raw == null) return null;
        if (!(raw instanceof Number number)) {
            throw BidToolException.badParam("inloe_ledger_query." + name + " 应为数字");
        }
        try {
            return new BigDecimal(number.toString());
        } catch (NumberFormatException e) {
            throw BidToolException.badParam("inloe_ledger_query." + name + " 不是合法数字");
        }
    }

    private static LocalDate date(Map<String, Object> input, String name) {
        String raw = text(input, name);
        if (raw == null) return null;
        try {
            return LocalDate.parse(raw);
        } catch (DateTimeParseException e) {
            throw BidToolException.badParam("inloe_ledger_query." + name + " 应为 YYYY-MM-DD 日期");
        }
    }

    private static void requireDateRange(String name, LocalDate from, LocalDate to) {
        if (from != null && to != null && from.isAfter(to)) {
            throw BidToolException.badParam("inloe_ledger_query." + name + " 不能晚于对应结束日期");
        }
    }

    private static int intValue(Map<String, Object> input, String name, int fallback) {
        Object raw = input.get(name);
        if (raw == null) return fallback;
        if (!(raw instanceof Number number)) {
            throw BidToolException.badParam("inloe_ledger_query." + name + " 应为整数");
        }
        try {
            return new BigDecimal(number.toString()).intValueExact();
        } catch (ArithmeticException | NumberFormatException e) {
            throw BidToolException.badParam("inloe_ledger_query." + name + " 应为整数");
        }
    }
}
