package com.inloe.poc.datahub;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.inloe.poc.bid.tools.BidToolException;
import com.inloe.poc.persistence.TaskPersistence;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;

class DatahubCoreTest {

    private final DatasetDefinition dataset = DatahubFixtures.ledgerDataset();
    private final QueryValidator validator = new QueryValidator();
    private final QueryPlanner planner = new QueryPlanner();

    private QueryPlanner.QueryPlan plan(Map<String, Object> params) {
        return planner.plan(validator.validate(DataQuery.from(params), dataset));
    }

    private static Map<String, Object> filters(Object... pairs) {
        Map<String, Object> filters = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            filters.put((String) pairs[i], pairs[i + 1]);
        }
        return filters;
    }

    @Test
    void plannerBuildsParameterizedDetailQueryAndExcludesSensitiveAndVirtualFields() {
        QueryPlanner.QueryPlan plan = plan(DatahubFixtures.query("ledger_contract",
                filters("company", DatahubFixtures.eq("信息公司"))));

        assertThat(plan.grouped()).isFalse();
        assertThat(plan.summarySql()).isEqualTo(
                "SELECT COUNT(*) AS totalCount, COALESCE(SUM(total_amount), 0) AS totalAmountSum, "
                        + "COALESCE(SUM(received_amount), 0) AS receivedAmountSum, "
                        + "COALESCE(SUM(paid_amount), 0) AS paidAmountSum "
                        + "FROM inloe_ledger_contract WHERE company = ?");
        assertThat(plan.summaryArgs()).containsExactly("信息公司");
        assertThat(plan.rowsSql())
                .startsWith("SELECT company AS company, contract_no AS contractNo")
                .contains("FROM inloe_ledger_contract WHERE company = ?")
                .contains("ORDER BY contract_no ASC, company ASC LIMIT ? OFFSET ?")
                .doesNotContain("internal_note")
                .doesNotContain("AS internalNote")
                .doesNotContain("AS keyword")
                .doesNotContain("AS category,");
        assertThat(plan.rowsArgs()).containsExactly("信息公司", 20, 0);
        assertThat(plan.projectedFields())
                .extracting(DatasetField::fieldCode)
                .doesNotContain("internalNote", "keyword", "category");
        assertThat(plan.groupCountSql()).isNull();
    }

    @Test
    void plannerParameterizesAllFiltersAndKeepsValuesOutOfSql() {
        String injection = "x' OR 1=1 --";
        Map<String, Object> query = new LinkedHashMap<>();
        query.put("dataset", "ledger_contract");
        query.put("filters", filters(
                "company", DatahubFixtures.eq("信息公司"),
                "contractStatus", DatahubFixtures.condition("in", List.of("履约中", "履约延期")),
                "signingType", DatahubFixtures.eq("采购及采购框架"),
                "incomeExpenseType", DatahubFixtures.eq("支出"),
                "openClosedType", DatahubFixtures.eq("闭口合同"),
                "relatedTransaction", DatahubFixtures.condition("eq", true),
                "handler", DatahubFixtures.eq("张三"),
                "counterpartyName", DatahubFixtures.condition("contains", "某公司"),
                "category", DatahubFixtures.condition("contains", "采购"),
                "keyword", DatahubFixtures.condition("contains", injection),
                "totalAmount", DatahubFixtures.condition("between", List.of(100, 1000)),
                "executionStartDate", DatahubFixtures.condition("between",
                        List.of("2025-01-01", "2025-12-31")),
                "executionEndDate", DatahubFixtures.condition("gte", "2026-01-01")));
        query.put("metrics", List.of("totalCount"));
        query.put("sort", List.of(DatahubFixtures.sort("totalAmount", "desc")));
        query.put("limit", 5);
        query.put("offset", 10);

        QueryPlanner.QueryPlan plan = plan(query);

        assertThat(plan.summarySql())
                .isEqualTo("SELECT COUNT(*) AS totalCount FROM inloe_ledger_contract WHERE "
                        + "company = ? AND contract_status IN (?, ?) AND signing_type = ? "
                        + "AND income_expense_type = ? AND open_closed_type = ? "
                        + "AND related_transaction = ? AND handler = ? "
                        + "AND LOCATE(?, counterparty_name) > 0 "
                        + "AND (LOCATE(?, category1) > 0 OR LOCATE(?, category2) > 0 OR LOCATE(?, category3) > 0) "
                        + "AND (LOCATE(?, contract_no) > 0 OR LOCATE(?, contract_name) > 0 "
                        + "OR LOCATE(?, counterparty_name) > 0 OR LOCATE(?, counterparty_code) > 0 "
                        + "OR LOCATE(?, subject_name) > 0) "
                        + "AND total_amount >= ? AND total_amount <= ? "
                        + "AND execution_start_date >= ? AND execution_start_date <= ? "
                        + "AND execution_end_date >= ?");
        assertThat(plan.rowsSql())
                .contains("ORDER BY total_amount DESC, contract_no ASC, company ASC LIMIT ? OFFSET ?")
                .doesNotContain(injection)
                .doesNotContain("信息公司")
                .doesNotContain("张三")
                .doesNotContain("某公司");
        assertThat(plan.rowsArgs()).containsExactly(
                "信息公司", "履约中", "履约延期", "采购及采购框架", "支出", "闭口合同", 1, "张三",
                "某公司",
                "采购", "采购", "采购",
                injection, injection, injection, injection, injection,
                new BigDecimal("100"), new BigDecimal("1000"),
                java.sql.Date.valueOf("2025-01-01"),
                java.sql.Date.valueOf("2025-12-31"),
                java.sql.Date.valueOf("2026-01-01"),
                5, 10);
    }

    @Test
    void plannerTieBreaksSortByContractNoWithCompanyOnly() {
        QueryPlanner.QueryPlan plan = plan(DatahubFixtures.query("ledger_contract",
                filters("company", DatahubFixtures.eq("数科"))));
        QueryPlanner.QueryPlan sorted = plan(Map.of(
                "dataset", "ledger_contract",
                "filters", filters("company", DatahubFixtures.eq("数科")),
                "sort", List.of(DatahubFixtures.sort("contractNo", "desc"))));

        assertThat(plan.rowsSql()).endsWith("ORDER BY contract_no ASC, company ASC LIMIT ? OFFSET ?");
        assertThat(sorted.rowsSql()).endsWith("ORDER BY contract_no DESC, company ASC LIMIT ? OFFSET ?");
    }

    @Test
    void plannerBuildsGroupedStatusQueryAndGroupCount() {
        QueryPlanner.QueryPlan plan = plan(Map.of(
                "dataset", "ledger_contract",
                "filters", filters("company", DatahubFixtures.eq("数科")),
                "groupBy", List.of("contractStatus"),
                "metrics", List.of("totalCount"),
                "sort", List.of(DatahubFixtures.sort("totalCount", "desc"))));

        assertThat(plan.grouped()).isTrue();
        assertThat(plan.summarySql())
                .isEqualTo("SELECT COUNT(*) AS totalCount FROM inloe_ledger_contract WHERE company = ?");
        assertThat(plan.summaryArgs()).containsExactly("数科");
        assertThat(plan.rowsSql()).isEqualTo(
                "SELECT contract_status AS contractStatus, COUNT(*) AS totalCount "
                        + "FROM inloe_ledger_contract WHERE company = ? "
                        + "GROUP BY contract_status ORDER BY totalCount DESC, contract_status ASC "
                        + "LIMIT ? OFFSET ?");
        assertThat(plan.rowsArgs()).containsExactly("数科", 20, 0);
        assertThat(plan.groupCountSql()).isEqualTo(
                "SELECT COUNT(*) AS total FROM (SELECT 1 FROM inloe_ledger_contract WHERE company = ? "
                        + "GROUP BY contract_status) AS grouped_rows");
        assertThat(plan.groupCountArgs()).containsExactly("数科");
        assertThat(plan.projectedFields()).extracting(DatasetField::fieldCode)
                .containsExactly("contractStatus");
        assertThat(plan.metrics()).isEmpty();
    }

    @Test
    void plannerRejectsIllegalMetadataIdentifiers() {
        DatasetDefinition bad = new DatasetDefinition(
                "bad", "坏数据集", "", "inloe_ledger_contract; DROP TABLE x", "MYSQL", "ACTIVE",
                null, List.of(DatahubFixtures.OPS_KB), List.of("company"),
                List.of(), "2026-12-20T12:00:00", 1L, dataset.fields(), dataset.metrics());
        QueryValidator.ValidatedQuery validated = validator.validate(
                DataQuery.from(DatahubFixtures.query("bad",
                        filters("company", DatahubFixtures.eq("信息公司")))), bad);
        assertThatThrownBy(() -> planner.plan(validated))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("物理表名非法");
    }

    @Test
    void dataQueryRejectsSqlAndUnknownKeysAndOutOfRangePagination() {
        assertInvalid(Map.of("dataset", "ledger_contract", "sql", "SELECT * FROM x"));
        assertInvalid(Map.of("dataset", "ledger_contract", "table", "inloe_ledger_contract"));
        assertInvalid(Map.of("dataset", ""));
        assertInvalid(Map.of("dataset", "ledger_contract", "limit", 0));
        assertInvalid(Map.of("dataset", "ledger_contract", "limit", 101));
        assertInvalid(Map.of("dataset", "ledger_contract", "offset", -1));
        assertInvalid(Map.of("dataset", "ledger_contract", "offset", 10_001));
        assertInvalid(Map.of("dataset", "ledger_contract", "filters",
                filters("company", DatahubFixtures.condition("eq", null))));
        assertInvalid(Map.of("dataset", "ledger_contract", "filters",
                filters("company", DatahubFixtures.condition("in", List.of()))));
        assertInvalid(Map.of("dataset", "ledger_contract", "filters",
                filters("company", DatahubFixtures.condition("between", List.of(1)))));
        assertInvalid(Map.of("dataset", "ledger_contract", "filters",
                filters("company", Map.of("op", "eq", "value", "信息公司", "raw", "x=1"))));
        assertInvalid(Map.of("dataset", "ledger_contract", "groupBy",
                List.of("contractStatus", "contractStatus")));
    }

    @Test
    void validatorEnforcesMetadataWhitelistTypesEnumsAndRanges() {
        assertInvalidQuery(filters("company", DatahubFixtures.eq("信息公司"), "contract_no",
                DatahubFixtures.eq("HT-001")), "不支持的筛选字段：contract_no");
        assertInvalidQuery(filters("company", DatahubFixtures.eq("信息公司"), "contractNo",
                DatahubFixtures.condition("like", "HT")), "仅支持 eq/in/contains/gte/lte/between");
        assertInvalidQuery(filters("company", DatahubFixtures.eq("其他")), "取值不在枚举内");
        assertInvalidQuery(filters("company", DatahubFixtures.eq("信息公司"), "totalAmount",
                DatahubFixtures.condition("contains", "100")), "不支持操作符 contains");
        assertInvalidQuery(filters("company", DatahubFixtures.eq("信息公司"), "relatedTransaction",
                DatahubFixtures.eq("true")), "应为布尔值");
        assertInvalidQuery(filters("company", DatahubFixtures.eq("信息公司"), "totalAmount",
                DatahubFixtures.condition("between", List.of(1000, 100))), "下限不能大于上限");
        assertInvalidQuery(filters("company", DatahubFixtures.eq("信息公司"), "executionStartDate",
                DatahubFixtures.eq("2026/01/01")), "YYYY-MM-DD");
        assertInvalidQuery(filters("company", DatahubFixtures.eq("信息公司"), "internalNote",
                DatahubFixtures.eq("x")), "字段不允许筛选：internalNote");
        assertInvalidQuery(filters("company", DatahubFixtures.eq("信息公司")), "不支持的分组字段",
                () -> Map.of("groupBy", List.of("missingField")));
        assertInvalidQuery(filters("company", DatahubFixtures.eq("信息公司")), "字段不允许分组",
                () -> Map.of("groupBy", List.of("internalNote")));
        assertInvalidQuery(filters("company", DatahubFixtures.eq("信息公司")), "字段不允许分组",
                () -> Map.of("groupBy", List.of("keyword")));
        assertInvalidQuery(filters("company", DatahubFixtures.eq("信息公司")), "不支持的指标",
                () -> Map.of("metrics", List.of("unknownMetric")));
        assertInvalidQuery(filters("company", DatahubFixtures.eq("信息公司")), "不支持按字段排序",
                () -> Map.of("sort", List.of(DatahubFixtures.sort("handler", "asc"))));
        assertInvalidQuery(filters("company", DatahubFixtures.eq("信息公司")), "不支持按字段排序",
                () -> Map.of("sort", List.of(DatahubFixtures.sort("internalNote", "asc"))));
        assertInvalidQuery(Map.of(), "必须提供范围筛选字段：company");
    }

    @Test
    void validatorRequiresRowScopeFieldWithEqOrIn() {
        DatasetField orgField = DatahubFixtures.field("org", "org", "组织", "string", "dimension", null,
                List.of(), List.of("eq", "in", "contains"), List.of(), false, true, false, true,
                false, 1);
        DatasetDefinition scoped = new DatasetDefinition("scoped", "测试", "", "t_scoped", "MYSQL",
                "ACTIVE", "org", List.of(DatahubFixtures.OPS_KB), List.of("org"), List.of(),
                "2026-12-20T12:00:00", 1L, List.of(orgField), List.of());
        assertThatThrownBy(() -> validator.validate(
                DataQuery.from(DatahubFixtures.query("scoped",
                        filters("org", DatahubFixtures.condition("contains", "北京")))), scoped))
                .isInstanceOfSatisfying(BidToolException.class, e -> {
                    assertThat(e.code()).isEqualTo(DatahubErrors.INVALID);
                    assertThat(e.getMessage()).contains("仅支持 eq 或 in");
                });
        org.assertj.core.api.Assertions.assertThatCode(() -> validator.validate(
                DataQuery.from(DatahubFixtures.query("scoped",
                        filters("org", DatahubFixtures.condition("in", List.of("北京", "天津"))))), scoped))
                .doesNotThrowAnyException();
    }

    private void assertInvalid(Map<String, Object> params) {
        assertThatThrownBy(() -> DataQuery.from(params))
                .isInstanceOfSatisfying(BidToolException.class, e -> {
                    assertThat(e.code()).isEqualTo(DatahubErrors.INVALID);
                    assertThat(e.status()).isEqualTo(400);
                });
    }

    private void assertInvalidQuery(Map<String, Object> filters, String message) {
        assertInvalidQuery(filters, message, Map::of);
    }

    private void assertInvalidQuery(Map<String, Object> filters, String message,
            java.util.function.Supplier<Map<String, Object>> extra) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("dataset", "ledger_contract");
        params.put("filters", filters);
        params.putAll(extra.get());
        assertThatThrownBy(() -> validator.validate(DataQuery.from(params), dataset))
                .isInstanceOfSatisfying(BidToolException.class, e -> {
                    assertThat(e.code()).isEqualTo(DatahubErrors.INVALID);
                    assertThat(e.status()).isEqualTo(400);
                    assertThat(e.getMessage()).contains(message);
                });
    }

    @Test
    void queryServiceReturnsEnvelopeAndAuditsStructureOnly() {
        DatasetRegistry registry = mock(DatasetRegistry.class);
        DatasetConnector connector = mock(DatasetConnector.class);
        TaskPersistence persistence = mock(TaskPersistence.class);
        when(registry.find("ledger_contract")).thenReturn(Optional.of(dataset));
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("totalCount", 3L);
        summary.put("totalAmountSum", new BigDecimal("320.50"));
        summary.put("receivedAmountSum", new BigDecimal("150.00"));
        summary.put("paidAmountSum", new BigDecimal("80.00"));
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("contractNo", "HT-001");
        row.put("contractName", "示例合同");
        when(connector.execute(any())).thenReturn(new DatasetConnector.Page(
                3L, summary, 3L, List.of(), List.of(row)));
        DatahubQueryService service = new DatahubQueryService(registry, validator, planner,
                connector, new DatahubAuditService(persistence));

        Map<String, Object> result = service.query("tenant_001", "task_ops",
                List.of(DatahubFixtures.OPS_KB), DatahubFixtures.query("ledger_contract",
                        filters("company", DatahubFixtures.eq("信息公司"))));

        assertThat(result)
                .containsEntry("source", "datahub")
                .containsEntry("dataset", "ledger_contract")
                .containsEntry("total", 3L)
                .containsEntry("returned", 1)
                .containsEntry("offset", 0)
                .containsEntry("limit", 20);
        @SuppressWarnings("unchecked")
        Map<String, Object> resultSummary = (Map<String, Object>) result.get("summary");
        assertThat(resultSummary)
                .containsEntry("totalCount", 3L)
                .containsEntry("totalAmountSum", new BigDecimal("320.50"))
                .containsEntry("receivedAmountSum", new BigDecimal("150.00"))
                .containsEntry("paidAmountSum", new BigDecimal("80.00"));
        assertThat(result.get("groups")).asList().isEmpty();
        assertThat(result.get("rows")).asList().hasSize(1);
        assertThat(result.get("warnings")).asList().isEmpty();
        @SuppressWarnings("unchecked")
        Map<String, Object> freshness = (Map<String, Object>) result.get("freshness");
        assertThat(freshness)
                .containsEntry("updatedAt", "2026-12-20T12:00:00")
                .containsEntry("rowCount", 1577L);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> detail = ArgumentCaptor.forClass(Map.class);
        verify(persistence).recordAudit(eq("tenant_001"), eq("task_ops"), eq("AGENT"),
                eq("DATAHUB_QUERY"), eq("ledger_contract"), detail.capture());
        assertThat(detail.getValue())
                .containsEntry("mode", "query")
                .containsEntry("result", "SUCCESS")
                .containsEntry("filterKeys", "company")
                .containsEntry("groupBy", "")
                .containsEntry("metrics", "totalAmountSum,receivedAmountSum,paidAmountSum")
                .containsEntry("sort", "")
                .containsEntry("limit", 20)
                .containsEntry("offset", 0)
                .containsEntry("total", 3L)
                .containsEntry("returned", 1);
        assertThat(detail.getValue().toString())
                .doesNotContain("信息公司")
                .doesNotContain("HT-001")
                .doesNotContain("示例合同");
    }

    @Test
    void describeReturnsLogicalMetadataOnly() {
        DatasetRegistry registry = mock(DatasetRegistry.class);
        DatasetConnector connector = mock(DatasetConnector.class);
        TaskPersistence persistence = mock(TaskPersistence.class);
        when(registry.find("ledger_contract")).thenReturn(Optional.of(dataset));
        DatahubQueryService service = new DatahubQueryService(registry, validator, planner,
                connector, new DatahubAuditService(persistence));

        Map<String, Object> result = service.describe("tenant_001", "task_ops",
                List.of(DatahubFixtures.OPS_KB), "ledger_contract");

        assertThat(result).containsEntry("source", "datahub")
                .containsEntry("dataset", "ledger_contract")
                .containsEntry("rowScopeField", "company");
        assertThat(result.toString())
                .doesNotContain("inloe_ledger_contract")
                .doesNotContain("contract_no")
                .doesNotContain("internal_note")
                .doesNotContain("total_amount")
                .doesNotContain("received_amount")
                .doesNotContain("paid_amount")
                .doesNotContain("\"physicalColumn\"")
                .doesNotContain("\"searchColumns\"");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> fields = (List<Map<String, Object>>) result.get("fields");
        Map<String, Object> keyword = fields.stream()
                .filter(item -> "keyword".equals(item.get("field"))).findFirst().orElseThrow();
        assertThat(keyword)
                .containsEntry("searchable", true)
                .containsEntry("allowedOps", List.of("contains"));
        Map<String, Object> sensitive = fields.stream()
                .filter(item -> "internalNote".equals(item.get("field"))).findFirst().orElseThrow();
        assertThat(sensitive)
                .containsEntry("sensitive", true)
                .containsEntry("filterable", false)
                .containsEntry("sortable", false)
                .containsEntry("groupable", false);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> detail = ArgumentCaptor.forClass(Map.class);
        verify(persistence).recordAudit(eq("tenant_001"), eq("task_ops"), eq("AGENT"),
                eq("DATAHUB_QUERY"), eq("ledger_contract"), detail.capture());
        assertThat(detail.getValue())
                .containsEntry("mode", "describe")
                .containsEntry("result", "SUCCESS");
    }

    @Test
    void serviceMapsForbiddenUnavailableTimeoutAndAuditsFailures() {
        DatasetRegistry registry = mock(DatasetRegistry.class);
        DatasetConnector connector = mock(DatasetConnector.class);
        TaskPersistence persistence = mock(TaskPersistence.class);
        when(registry.find("ledger_contract")).thenReturn(Optional.of(dataset));
        DatahubQueryService service = new DatahubQueryService(registry, validator, planner,
                connector, new DatahubAuditService(persistence));
        Map<String, Object> params = DatahubFixtures.query("ledger_contract",
                filters("company", DatahubFixtures.eq("信息公司")));

        assertThatThrownBy(() -> service.query("tenant_001", "task_ops", List.of("other-kb"), params))
                .isInstanceOfSatisfying(BidToolException.class, e -> {
                    assertThat(e.code()).isEqualTo(DatahubErrors.FORBIDDEN);
                    assertThat(e.status()).isEqualTo(403);
                });
        assertThatThrownBy(() -> service.describe("tenant_001", "task_ops", List.of(), "ledger_contract"))
                .isInstanceOfSatisfying(BidToolException.class, e -> {
                    assertThat(e.code()).isEqualTo(DatahubErrors.FORBIDDEN);
                    assertThat(e.status()).isEqualTo(403);
                });

        when(connector.execute(any())).thenThrow(new QueryTimeoutException("slow"));
        assertThatThrownBy(() -> service.query("tenant_001", "task_ops",
                List.of(DatahubFixtures.OPS_KB), params))
                .isInstanceOfSatisfying(BidToolException.class, e -> {
                    assertThat(e.code()).isEqualTo(DatahubErrors.TIMEOUT);
                    assertThat(e.status()).isEqualTo(504);
                });

        org.mockito.Mockito.doThrow(new DataAccessResourceFailureException("db down"))
                .when(connector).execute(any());
        assertThatThrownBy(() -> service.query("tenant_001", "task_ops",
                List.of(DatahubFixtures.OPS_KB), params))
                .isInstanceOfSatisfying(BidToolException.class, e -> {
                    assertThat(e.code()).isEqualTo(DatahubErrors.UNAVAILABLE);
                    assertThat(e.status()).isEqualTo(503);
                });

        assertThatThrownBy(() -> service.query("tenant_001", "task_ops",
                List.of(DatahubFixtures.OPS_KB), DatahubFixtures.query("missing_dataset",
                        filters("company", DatahubFixtures.eq("信息公司")))))
                .isInstanceOfSatisfying(BidToolException.class, e -> {
                    assertThat(e.code()).isEqualTo(DatahubErrors.UNAVAILABLE);
                    assertThat(e.status()).isEqualTo(503);
                });

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> details = ArgumentCaptor.forClass(Map.class);
        verify(persistence, org.mockito.Mockito.times(5)).recordAudit(eq("tenant_001"),
                eq("task_ops"), eq("AGENT"), eq("DATAHUB_QUERY"), anyString(), details.capture());
        List<Map<String, Object>> values = details.getAllValues();
        assertThat(values).extracting(item -> item.get("errorCode"))
                .containsExactly(DatahubErrors.FORBIDDEN, DatahubErrors.FORBIDDEN,
                        DatahubErrors.TIMEOUT, DatahubErrors.UNAVAILABLE, DatahubErrors.UNAVAILABLE);
        assertThat(values).allSatisfy(item -> assertThat(item).containsEntry("result", "FAILED"));
        assertThat(values.toString()).doesNotContain("信息公司");
        verify(connector, org.mockito.Mockito.times(2)).execute(any());
    }

    @Test
    void serviceRejectsInvalidDslBeforePlanningAndDoesNotCallConnector() {
        DatasetRegistry registry = mock(DatasetRegistry.class);
        DatasetConnector connector = mock(DatasetConnector.class);
        TaskPersistence persistence = mock(TaskPersistence.class);
        when(registry.find("ledger_contract")).thenReturn(Optional.of(dataset));
        DatahubQueryService service = new DatahubQueryService(registry, validator, planner,
                connector, new DatahubAuditService(persistence));

        assertThatThrownBy(() -> service.query("tenant_001", "task_ops",
                List.of(DatahubFixtures.OPS_KB),
                DatahubFixtures.query("ledger_contract",
                        filters("company", DatahubFixtures.eq("信息公司"), "contract_no",
                                DatahubFixtures.eq("HT-001")))))
                .isInstanceOfSatisfying(BidToolException.class, e -> {
                    assertThat(e.code()).isEqualTo(DatahubErrors.INVALID);
                    assertThat(e.status()).isEqualTo(400);
                });
        verify(connector, never()).execute(any());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> detail = ArgumentCaptor.forClass(Map.class);
        verify(persistence).recordAudit(eq("tenant_001"), eq("task_ops"), eq("AGENT"),
                eq("DATAHUB_QUERY"), eq("ledger_contract"), detail.capture());
        assertThat(detail.getValue())
                .containsEntry("result", "FAILED")
                .containsEntry("errorCode", DatahubErrors.INVALID);
        assertThat(detail.getValue().toString())
                .doesNotContain("信息公司")
                .doesNotContain("HT-001");
    }

    @Test
    void errorStatusMappingIsStable() {
        List<String> keys = new ArrayList<>();
        keys.add(DatahubErrors.INVALID);
        assertThat(keys).isNotEmpty();
        assertThat(DatahubErrors.invalid("x").status()).isEqualTo(400);
        assertThat(DatahubErrors.forbidden("x").status()).isEqualTo(403);
        assertThat(DatahubErrors.unavailable("x").status()).isEqualTo(503);
        assertThat(DatahubErrors.timeout("x").status()).isEqualTo(504);
    }
}
