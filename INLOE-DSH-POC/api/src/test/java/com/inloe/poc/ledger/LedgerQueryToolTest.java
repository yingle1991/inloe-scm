package com.inloe.poc.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.inloe.poc.bid.tools.BidTool;
import com.inloe.poc.bid.tools.BidToolContext;
import com.inloe.poc.bid.tools.BidToolDispatcher;
import com.inloe.poc.bid.tools.BidToolException;
import com.inloe.poc.bid.tools.BidToolLevel;
import com.inloe.poc.bid.tools.BidToolRegistry;
import com.inloe.poc.bid.tools.BidToolValidator;
import com.inloe.poc.bid.tools.InternalTokenService;
import com.inloe.poc.config.InternalApiProperties;
import com.inloe.poc.datahub.DatahubAuditService;
import com.inloe.poc.datahub.DatahubErrors;
import com.inloe.poc.datahub.DatahubFixtures;
import com.inloe.poc.datahub.DatahubQueryService;
import com.inloe.poc.datahub.DatasetConnector;
import com.inloe.poc.datahub.DatasetDefinition;
import com.inloe.poc.datahub.DatasetRegistry;
import com.inloe.poc.datahub.QueryPlanner;
import com.inloe.poc.datahub.QueryValidator;
import com.inloe.poc.persistence.TaskPersistence;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;

class LedgerQueryToolTest {

    private final DatasetDefinition dataset = DatahubFixtures.ledgerDataset();
    private final DatasetRegistry registry = mock(DatasetRegistry.class);
    private final DatasetConnector connector = mock(DatasetConnector.class);
    private final TaskPersistence persistence = mock(TaskPersistence.class);
    private final QueryValidator validator = new QueryValidator();
    private final QueryPlanner planner = new QueryPlanner();
    private final DatahubQueryService datahub = new DatahubQueryService(registry, validator, planner,
            connector, new DatahubAuditService(persistence));
    private final LedgerQueryService service = new LedgerQueryService(datahub);
    private final LedgerQueryTool tool = new LedgerQueryTool(service);
    private final BidToolContext scoped = new BidToolContext("tenant_001", "org_1", "project_001",
            "task_ops", "viewer", List.of(DatahubFixtures.OPS_KB));

    @BeforeEach
    void setUp() {
        when(registry.find("ledger_contract")).thenReturn(Optional.of(dataset));
    }

    private static DatasetConnector.Page detailPage() {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("totalCount", 3L);
        summary.put("totalAmountSum", new BigDecimal("320.50"));
        summary.put("receivedAmountSum", new BigDecimal("150.00"));
        summary.put("paidAmountSum", new BigDecimal("80.00"));
        Map<String, Object> row1 = new LinkedHashMap<>();
        row1.put("contractNo", "HT-001");
        row1.put("contractName", "示例合同一");
        row1.put("totalAmount", new BigDecimal("120.50"));
        Map<String, Object> row2 = new LinkedHashMap<>();
        row2.put("contractNo", "HT-002");
        row2.put("contractName", "示例合同二");
        row2.put("totalAmount", new BigDecimal("200.00"));
        return new DatasetConnector.Page(3L, summary, 3L, List.of(), List.of(row1, row2));
    }

    private static DatasetConnector.Page groupedPage() {
        List<Map<String, Object>> groups = List.of(
                Map.of("contractStatus", "履约延期", "totalCount", 2L),
                Map.of("contractStatus", "履约中", "totalCount", 1L));
        return new DatasetConnector.Page(3L, Map.of("totalCount", 3L), 2L, groups, List.of());
    }

    @Test
    void registersReadOnlyT1ToolWithStructuredParams() {
        assertThat(tool.spec().name()).isEqualTo("inloe_ledger_query");
        assertThat(tool.spec().level()).isEqualTo(BidToolLevel.T1);
        assertThat(tool.spec().level().minRole()).isEqualTo("viewer");
        assertThat(tool.spec().param("company").required()).isTrue();
        assertThat(tool.spec().param("company").enumValues()).containsExactly("信息公司", "数科");
        assertThat(tool.spec().param("sortBy").enumValues()).contains("totalAmount", "contractNo");
        assertThat(tool.spec().param("status").type()).isEqualTo("string");
    }

    @Test
    void requiresBoundKnowledgeBaseContext() {
        BidToolContext unscoped = new BidToolContext("tenant_001", "project_001", "task_001", "viewer");
        assertThatThrownBy(() -> tool.execute(unscoped, Map.of("company", "信息公司")))
                .isInstanceOfSatisfying(BidToolException.class, e -> {
                    assertThat(e.code()).isEqualTo(BidToolException.FORBIDDEN);
                    assertThat(e.status()).isEqualTo(403);
                });
        verify(connector, never()).execute(any());
        verify(persistence, never()).recordAudit(anyString(), anyString(), anyString(),
                anyString(), anyString(), any());
    }

    @Test
    void executesStructuredQueryThroughDatahubAndReturnsLegacyShape() {
        when(connector.execute(any())).thenReturn(detailPage(), groupedPage());

        Map<String, Object> result = tool.execute(scoped, Map.ofEntries(
                Map.entry("company", "数科"),
                Map.entry("status", "履约中,履约延期"),
                Map.entry("signingType", "采购及采购框架"),
                Map.entry("incomeExpenseType", "支出"),
                Map.entry("openClosedType", "闭口合同"),
                Map.entry("relatedTransaction", true),
                Map.entry("handler", "张三"),
                Map.entry("counterparty", "某公司"),
                Map.entry("category", "采购"),
                Map.entry("keyword", "示例"),
                Map.entry("minTotalAmount", 100),
                Map.entry("maxTotalAmount", 1000),
                Map.entry("startDateFrom", "2025-01-01"),
                Map.entry("startDateTo", "2025-12-31"),
                Map.entry("endDateFrom", "2026-01-01"),
                Map.entry("endDateTo", "2026-12-31"),
                Map.entry("sortBy", "totalAmount"),
                Map.entry("sortOrder", "desc"),
                Map.entry("limit", 5),
                Map.entry("offset", 10)));

        assertThat(result)
                .containsEntry("source", "inloe-ledger")
                .containsEntry("total", 3L)
                .containsEntry("returned", 2)
                .containsEntry("limit", 5)
                .containsEntry("offset", 10);
        @SuppressWarnings("unchecked")
        Map<String, Object> summary = (Map<String, Object>) result.get("summary");
        assertThat(summary)
                .containsEntry("totalCount", 3L)
                .containsEntry("totalAmountSum", new BigDecimal("320.50"))
                .containsEntry("receivedAmountSum", new BigDecimal("150.00"))
                .containsEntry("paidAmountSum", new BigDecimal("80.00"));
        assertThat(summary.get("statusCounts")).asList().containsExactly(
                Map.of("status", "履约延期", "count", 2L),
                Map.of("status", "履约中", "count", 1L));
        assertThat(result.get("rows")).asList().hasSize(2);

        ArgumentCaptor<QueryPlanner.QueryPlan> plans = ArgumentCaptor.forClass(QueryPlanner.QueryPlan.class);
        verify(connector, times(2)).execute(plans.capture());
        List<QueryPlanner.QueryPlan> executed = plans.getAllValues();
        QueryPlanner.QueryPlan detailPlan = executed.get(0);
        QueryPlanner.QueryPlan statusPlan = executed.get(1);

        assertThat(detailPlan.grouped()).isFalse();
        assertThat(detailPlan.summarySql())
                .contains("COUNT(*) AS totalCount")
                .contains("COALESCE(SUM(total_amount), 0) AS totalAmountSum")
                .contains("COALESCE(SUM(received_amount), 0) AS receivedAmountSum")
                .contains("COALESCE(SUM(paid_amount), 0) AS paidAmountSum");
        assertThat(detailPlan.rowsSql())
                .contains("contract_status IN (?, ?)")
                .contains("related_transaction = ?")
                .contains("LOCATE(?, counterparty_name) > 0")
                .contains("(LOCATE(?, category1) > 0 OR LOCATE(?, category2) > 0 OR LOCATE(?, category3) > 0)")
                .contains("LOCATE(?, contract_no) > 0")
                .contains("execution_start_date >= ?")
                .contains("execution_start_date <= ?")
                .contains("ORDER BY total_amount DESC, contract_no ASC, company ASC LIMIT ? OFFSET ?")
                .doesNotContain("示例")
                .doesNotContain("张三")
                .doesNotContain("某公司");
        List<Object> expectedWhereArgs = new ArrayList<>(List.of(
                "数科", "履约中", "履约延期", "采购及采购框架", "支出", "闭口合同", 1, "张三",
                "某公司", "采购", "采购", "采购", "示例", "示例", "示例", "示例", "示例",
                new BigDecimal("100"), new BigDecimal("1000"),
                java.sql.Date.valueOf("2025-01-01"), java.sql.Date.valueOf("2025-12-31"),
                java.sql.Date.valueOf("2026-01-01"), java.sql.Date.valueOf("2026-12-31")));
        assertThat(detailPlan.summaryArgs()).isEqualTo(expectedWhereArgs);
        assertThat(detailPlan.rowsArgs()).hasSize(expectedWhereArgs.size() + 2);
        assertThat(detailPlan.rowsArgs()).endsWith(5, 10);

        assertThat(statusPlan.grouped()).isTrue();
        assertThat(statusPlan.rowsSql())
                .contains("SELECT contract_status AS contractStatus, COUNT(*) AS totalCount")
                .contains("GROUP BY contract_status ORDER BY totalCount DESC, contract_status ASC LIMIT ? OFFSET ?");
        assertThat(statusPlan.rowsArgs()).hasSize(expectedWhereArgs.size() + 2);
        assertThat(statusPlan.rowsArgs()).endsWith(100, 0);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> details = ArgumentCaptor.forClass(Map.class);
        verify(persistence, times(2)).recordAudit(eq("tenant_001"), eq("task_ops"), eq("AGENT"),
                eq("DATAHUB_QUERY"), eq("ledger_contract"), details.capture());
        List<Map<String, Object>> audits = details.getAllValues();
        assertThat(audits.get(0))
                .containsEntry("mode", "query")
                .containsEntry("result", "SUCCESS")
                .containsEntry("filterKeys", "company,contractStatus,signingType,incomeExpenseType,"
                        + "openClosedType,relatedTransaction,handler,counterpartyName,category,keyword,"
                        + "totalAmount,executionStartDate,executionEndDate")
                .containsEntry("metrics", "totalAmountSum,receivedAmountSum,paidAmountSum")
                .containsEntry("sort", "totalAmount:desc")
                .containsEntry("limit", 5)
                .containsEntry("offset", 10)
                .containsEntry("total", 3L)
                .containsEntry("returned", 2);
        assertThat(audits.get(1))
                .containsEntry("groupBy", "contractStatus")
                .containsEntry("metrics", "totalCount")
                .containsEntry("sort", "totalCount:desc")
                .containsEntry("limit", 100)
                .containsEntry("offset", 0)
                .containsEntry("total", 2L)
                .containsEntry("returned", 2);
        assertThat(audits.toString())
                .doesNotContain("数科", "示例", "张三", "某公司", "采购及采购框架", "HT-001");
    }

    @Test
    void mapsMissingContractStatusToUnfilled() {
        Map<String, Object> detailRow = new LinkedHashMap<>();
        detailRow.put("contractNo", "HT-003");
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("totalCount", 1L);
        summary.put("totalAmountSum", BigDecimal.ZERO);
        summary.put("receivedAmountSum", BigDecimal.ZERO);
        summary.put("paidAmountSum", BigDecimal.ZERO);
        DatasetConnector.Page detail = new DatasetConnector.Page(1L, summary, 1L, List.of(),
                List.of(detailRow));
        DatasetConnector.Page grouped = new DatasetConnector.Page(1L, Map.of("totalCount", 1L), 1L,
                List.of(Map.of("totalCount", 1L)), List.of());
        when(connector.execute(any())).thenReturn(detail, grouped);

        Map<String, Object> result = tool.execute(scoped, Map.of("company", "信息公司"));

        @SuppressWarnings("unchecked")
        Map<String, Object> resultSummary = (Map<String, Object>) result.get("summary");
        assertThat(resultSummary.get("statusCounts")).asList()
                .containsExactly(Map.of("status", "未填写", "count", 1L));
    }

    @Test
    void translatesDatahubFailuresToLedgerUnavailableAndAuditsWithoutValues() {
        when(connector.execute(any())).thenThrow(new DataAccessResourceFailureException("table missing"));

        assertThatThrownBy(() -> tool.execute(scoped, Map.of(
                "company", "信息公司", "keyword", "保密关键词XYZ")))
                .isInstanceOfSatisfying(BidToolException.class, e -> {
                    assertThat(e.code()).isEqualTo(LedgerQueryTool.UNAVAILABLE);
                    assertThat(e.status()).isEqualTo(503);
                });

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> detail = ArgumentCaptor.forClass(Map.class);
        verify(persistence).recordAudit(eq("tenant_001"), eq("task_ops"), eq("AGENT"),
                eq("DATAHUB_QUERY"), eq("ledger_contract"), detail.capture());
        assertThat(detail.getValue())
                .containsEntry("result", "FAILED")
                .containsEntry("errorCode", DatahubErrors.UNAVAILABLE);
        assertThat(detail.getValue().toString())
                .doesNotContain("保密关键词XYZ")
                .doesNotContain("信息公司");
    }

    @Test
    void dispatcherRejectsUnscopedTokenAndAllowsScopedToken() {
        when(connector.execute(any())).thenReturn(detailPage(), groupedPage());
        InternalTokenService tokens = new InternalTokenService(new ObjectMapper(),
                new InternalApiProperties("db-tools-secret", 60));
        BidToolDispatcher dispatcher = new BidToolDispatcher(
                new BidToolRegistry(new ArrayList<BidTool>(List.of(tool))),
                new BidToolValidator(), tokens, persistence);
        String unscopedToken = tokens.mint("tenant_001", "project_001", "task_001", "viewer",
                Duration.ofMinutes(5));
        assertThatThrownBy(() -> dispatcher.invoke("Bearer " + unscopedToken, "inloe_ledger_query",
                Map.of("company", "信息公司")))
                .isInstanceOfSatisfying(BidToolException.class, e -> {
                    assertThat(e.code()).isEqualTo(BidToolException.FORBIDDEN);
                    assertThat(e.status()).isEqualTo(403);
                });
        verify(connector, never()).execute(any());

        String scopedToken = tokens.mint("tenant_001", null, "project_001", "task_ops", "viewer",
                List.of(DatahubFixtures.OPS_KB), Duration.ofMinutes(5));
        Map<String, Object> response = dispatcher.invoke("Bearer " + scopedToken,
                "inloe_ledger_query", Map.of("company", "信息公司"));
        assertThat(response).containsEntry("tool", "inloe_ledger_query");
        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) response.get("result");
        assertThat(result).containsEntry("source", "inloe-ledger").containsEntry("total", 3L);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> deniedDetail = ArgumentCaptor.forClass(Map.class);
        verify(persistence).recordAudit(eq("tenant_001"), eq("task_001"), eq("AGENT"),
                eq("BID_TOOL_INVOKED"), eq("inloe_ledger_query"), deniedDetail.capture());
        assertThat(deniedDetail.getValue())
                .containsEntry("status", "DENIED")
                .containsEntry("errorCode", BidToolException.FORBIDDEN);
    }

    @Test
    void serviceRejectsInvalidQueryWithoutTouchingConnector() {
        assertThatThrownBy(() -> tool.execute(scoped, Map.of("company", "信息公司", "limit", 999)))
                .isInstanceOfSatisfying(BidToolException.class, e -> {
                    assertThat(e.code()).isEqualTo(BidToolException.PARAM_INVALID);
                    assertThat(e.status()).isEqualTo(400);
                });
        verify(connector, never()).execute(any());
        verify(persistence, never()).recordAudit(anyString(), anyString(), anyString(),
                anyString(), anyString(), any());
    }
}
