package com.inloe.poc.datahub;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 测试用 ledger_contract 数据集元数据（与 db/migrations/20261232_datahub.sql 语义一致）。 */
public final class DatahubFixtures {

    public static final String OPS_KB = "133ce878-2fc0-41ca-925e-5f26cb40b1c9";

    private static final List<String> STRING_OPS = List.of("eq", "in", "contains");
    private static final List<String> ENUM_OPS = List.of("eq", "in");
    private static final List<String> RANGE_OPS = List.of("eq", "gte", "lte", "between");

    private DatahubFixtures() {
    }

    public static DatasetDefinition ledgerDataset() {
        return ledgerDataset(OPS_KB);
    }

    public static DatasetDefinition ledgerDataset(String allowedKb) {
        List<DatasetField> fields = new ArrayList<>();
        int order = 1;
        fields.add(field("company", "company", "公司", "enum", "dimension", null,
                List.of("信息公司", "数科"), ENUM_OPS, List.of(), false, true, false, true, false, order++));
        fields.add(field("contractNo", "contract_no", "合同编号", "string", "dimension", null,
                List.of(), STRING_OPS, List.of(), true, true, true, false, false, order++));
        fields.add(field("contractName", "contract_name", "合同名称", "string", "dimension", null,
                List.of(), STRING_OPS, List.of(), true, true, true, false, false, order++));
        fields.add(field("signingType", "signing_type", "签约类型", "enum", "dimension", null,
                List.of("采购及采购框架", "销售合同", "销售框架", "非采非销"), ENUM_OPS, List.of(),
                false, true, false, true, false, order++));
        fields.add(field("totalAmount", "total_amount", "合同总金额", "decimal", "metric", "元",
                List.of(), RANGE_OPS, List.of(), false, true, true, false, true, order++));
        fields.add(field("openClosedType", "open_closed_type", "开闭类型", "enum", "dimension", null,
                List.of("开口合同", "闭口合同"), ENUM_OPS, List.of(), false, true, false, true, false, order++));
        fields.add(field("relatedTransaction", "related_transaction", "是否关联交易", "boolean", "dimension", null,
                List.of(), ENUM_OPS, List.of(), false, true, false, true, false, order++));
        fields.add(field("incomeExpenseType", "income_expense_type", "收支类型", "enum", "dimension", null,
                List.of("不涉及", "支出", "收入"), ENUM_OPS, List.of(), false, true, false, true, false, order++));
        fields.add(field("executionStartDate", "execution_start_date", "执行开始日期", "date", "dimension", null,
                List.of(), RANGE_OPS, List.of(), false, true, true, true, false, order++));
        fields.add(field("executionEndDate", "execution_end_date", "执行结束日期", "date", "dimension", null,
                List.of(), RANGE_OPS, List.of(), false, true, true, true, false, order++));
        fields.add(field("handler", "handler", "经办人", "string", "dimension", null,
                List.of(), STRING_OPS, List.of(), false, true, false, true, false, order++));
        fields.add(field("category1", "category1", "合同一级分类", "string", "dimension", null,
                List.of(), STRING_OPS, List.of(), true, true, false, true, false, order++));
        fields.add(field("category2", "category2", "合同二级分类", "string", "dimension", null,
                List.of(), STRING_OPS, List.of(), true, true, false, true, false, order++));
        fields.add(field("category3", "category3", "合同三级分类", "string", "dimension", null,
                List.of(), STRING_OPS, List.of(), true, true, false, true, false, order++));
        fields.add(field("createdDate", "created_date", "创建日期", "date", "dimension", null,
                List.of(), RANGE_OPS, List.of(), false, true, true, true, false, order++));
        fields.add(field("contractStatus", "contract_status", "合同状态", "enum", "dimension", null,
                List.of("履约中", "履约完成", "履约延期", "履约延期完成", "履约未开始", "已签署", "已解除"),
                ENUM_OPS, List.of(), false, true, true, true, false, order++));
        fields.add(field("settlementMethod", "settlement_method", "结算方式", "string", "dimension", null,
                List.of(), STRING_OPS, List.of(), false, true, false, true, false, order++));
        fields.add(field("counterpartyName", "counterparty_name", "相对方名称", "string", "dimension", null,
                List.of(), STRING_OPS, List.of(), true, true, true, true, false, order++));
        fields.add(field("counterpartyCode", "counterparty_code", "相对方编码", "string", "dimension", null,
                List.of(), STRING_OPS, List.of(), true, true, true, true, false, order++));
        fields.add(field("subjectName", "subject_name", "标的物名称", "string", "dimension", null,
                List.of(), STRING_OPS, List.of(), true, true, false, false, false, order++));
        fields.add(field("receivedAmount", "received_amount", "已实收金额", "decimal", "metric", "元",
                List.of(), RANGE_OPS, List.of(), false, true, true, false, true, order++));
        fields.add(field("paidAmount", "paid_amount", "已实付金额", "decimal", "metric", "元",
                List.of(), RANGE_OPS, List.of(), false, true, true, false, true, order++));
        fields.add(new DatasetField("internalNote", "internal_note", "内部备注", "string", "dimension", null,
                List.of(), STRING_OPS, List.of(), false, true, true, true, false,
                "SENSITIVE", List.of(), order++));
        fields.add(field("keyword", null, "关键词", "string", "search", null,
                List.of(), List.of("contains"),
                List.of("contract_no", "contract_name", "counterparty_name", "counterparty_code", "subject_name"),
                true, true, false, false, false, order++));
        fields.add(field("category", null, "合同分类", "string", "search", null,
                List.of(), List.of("contains"), List.of("category1", "category2", "category3"),
                true, true, false, false, false, order++));

        List<MetricDefinition> metrics = List.of(
                new MetricDefinition("totalCount", "总行数", "COUNT", "*", "条",
                        "命中筛选条件的明细总行数", true, "按 COUNT(*) 统计"),
                new MetricDefinition("totalAmountSum", "合同总金额合计", "SUM", "total_amount", "元",
                        "合同总金额求和", true, "COALESCE 空值按 0 计"),
                new MetricDefinition("receivedAmountSum", "已实收金额合计", "SUM", "received_amount", "元",
                        "已实收金额求和", true, "COALESCE 空值按 0 计"),
                new MetricDefinition("paidAmountSum", "已实付金额合计", "SUM", "paid_amount", "元",
                        "已实付金额求和", true, "COALESCE 空值按 0 计"));

        return new DatasetDefinition(
                "ledger_contract", "履约统一台账", "信息公司/数科履约统一台账只读明细",
                "inloe_ledger_contract", "MYSQL", "ACTIVE", "company",
                allowedKb == null ? List.of() : List.of(allowedKb),
                List.of("contract_no", "company"),
                List.of("totalAmountSum", "receivedAmountSum", "paidAmountSum"),
                "2026-12-20T12:00:00", 1577L, fields, metrics);
    }

    public static DatasetField field(String fieldCode, String physicalColumn, String displayName,
            String dataType, String semanticType, String unit, List<String> enumValues,
            List<String> allowedOps, List<String> searchColumns, boolean searchable,
            boolean filterable, boolean sortable, boolean groupable, boolean aggregatable, int sortOrder) {
        return new DatasetField(fieldCode, physicalColumn, displayName, dataType, semanticType, unit,
                enumValues, allowedOps, searchColumns, searchable, filterable, sortable, groupable,
                aggregatable, "PUBLIC", List.of(), sortOrder);
    }

    public static Map<String, Object> eq(String value) {
        return condition("eq", value);
    }

    public static Map<String, Object> condition(String op, Object value) {
        Map<String, Object> condition = new LinkedHashMap<>();
        condition.put("op", op);
        condition.put("value", value);
        return condition;
    }

    public static Map<String, Object> sort(String field, String order) {
        Map<String, Object> sort = new LinkedHashMap<>();
        sort.put("field", field);
        sort.put("order", order);
        return sort;
    }

    public static Map<String, Object> query(String dataset, Map<String, Object> filters) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("dataset", dataset);
        params.put("filters", filters);
        return params;
    }
}
