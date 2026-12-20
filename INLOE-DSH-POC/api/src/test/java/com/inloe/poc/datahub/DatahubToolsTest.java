package com.inloe.poc.datahub;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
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
import com.inloe.poc.persistence.TaskPersistence;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class DatahubToolsTest {

    private final DatahubQueryService service = mock(DatahubQueryService.class);
    private final DataDescribeTool describeTool = new DataDescribeTool(service);
    private final DataQueryTool queryTool = new DataQueryTool(service);
    private final BidToolContext scoped = new BidToolContext("tenant_001", "org_1", "project_001",
            "task_ops", "viewer", List.of(DatahubFixtures.OPS_KB));

    @Test
    void registersReadOnlyT1StructuredTools() {
        assertThat(describeTool.spec().name()).isEqualTo("inloe_data_describe");
        assertThat(describeTool.spec().level()).isEqualTo(BidToolLevel.T1);
        assertThat(describeTool.spec().param("dataset").required()).isTrue();

        assertThat(queryTool.spec().name()).isEqualTo("inloe_data_query");
        assertThat(queryTool.spec().level()).isEqualTo(BidToolLevel.T1);
        assertThat(queryTool.spec().param("dataset").type()).isEqualTo("string");
        assertThat(queryTool.spec().param("filters").type()).isEqualTo("object");
        assertThat(queryTool.spec().param("groupBy").type()).isEqualTo("array");
        assertThat(queryTool.spec().param("metrics").type()).isEqualTo("array");
        assertThat(queryTool.spec().param("sort").type()).isEqualTo("array");
        assertThat(queryTool.spec().param("limit").type()).isEqualTo("integer");
        assertThat(queryTool.spec().param("offset").type()).isEqualTo("integer");
        assertThat(queryTool.spec().params()).extracting(com.inloe.poc.bid.tools.BidToolParam::name)
                .containsExactly("dataset", "filters", "groupBy", "metrics", "sort", "limit", "offset");
    }

    @Test
    void toolsRequireBoundKnowledgeBaseAndDelegateToService() {
        BidToolContext unscoped = new BidToolContext("tenant_001", "project_001", "task_001", "viewer");
        assertThatThrownBy(() -> describeTool.execute(unscoped, Map.of("dataset", "ledger_contract")))
                .isInstanceOfSatisfying(BidToolException.class, e -> {
                    assertThat(e.code()).isEqualTo(DatahubErrors.FORBIDDEN);
                    assertThat(e.status()).isEqualTo(403);
                });
        assertThatThrownBy(() -> queryTool.execute(unscoped, Map.of("dataset", "ledger_contract")))
                .isInstanceOfSatisfying(BidToolException.class, e -> {
                    assertThat(e.code()).isEqualTo(DatahubErrors.FORBIDDEN);
                    assertThat(e.status()).isEqualTo(403);
                });
        verify(service, never()).describe(any(), any(), any(), any());
        verify(service, never()).query(any(), any(), any(), any());

        when(service.describe("tenant_001", "task_ops", List.of(DatahubFixtures.OPS_KB), "ledger_contract"))
                .thenReturn(Map.of("dataset", "ledger_contract"));
        assertThat(describeTool.execute(scoped, Map.of("dataset", "ledger_contract")))
                .containsEntry("dataset", "ledger_contract");

        Map<String, Object> params = Map.of(
                "dataset", "ledger_contract",
                "filters", Map.of("company", Map.of("op", "eq", "value", "信息公司")),
                "limit", 10);
        when(service.query("tenant_001", "task_ops", List.of(DatahubFixtures.OPS_KB), params))
                .thenReturn(Map.of("source", "datahub", "total", 2L));
        assertThat(queryTool.execute(scoped, params))
                .containsEntry("source", "datahub")
                .containsEntry("total", 2L);
    }

    @Test
    void dispatcherRejectsUnscopedAndAcceptsScopedStructuredQuery() {
        TaskPersistence persistence = mock(TaskPersistence.class);
        InternalTokenService tokens = new InternalTokenService(new ObjectMapper(),
                new InternalApiProperties("db-tools-secret", 60));
        BidToolDispatcher dispatcher = new BidToolDispatcher(
                new BidToolRegistry(new ArrayList<BidTool>(List.of(describeTool, queryTool))),
                new BidToolValidator(), tokens, persistence);
        String unscopedToken = tokens.mint("tenant_001", "project_001", "task_001", "viewer",
                Duration.ofMinutes(5));
        assertThatThrownBy(() -> dispatcher.invoke("Bearer " + unscopedToken, "inloe_data_query",
                Map.of("dataset", "ledger_contract")))
                .isInstanceOfSatisfying(BidToolException.class, e -> {
                    assertThat(e.code()).isEqualTo(DatahubErrors.FORBIDDEN);
                    assertThat(e.status()).isEqualTo(403);
                });
        verify(service, never()).query(any(), any(), any(), any());

        Map<String, Object> params = Map.of(
                "dataset", "ledger_contract",
                "filters", Map.of("company", Map.of("op", "eq", "value", "数科")),
                "groupBy", List.of("contractStatus"),
                "metrics", List.of("totalCount"),
                "sort", List.of(Map.of("field", "totalCount", "order", "desc")),
                "limit", 10,
                "offset", 0);
        when(service.query(eq("tenant_001"), eq("task_ops"),
                eq(List.of(DatahubFixtures.OPS_KB)), eq(params)))
                .thenReturn(Map.of("source", "datahub", "total", 2L));
        String scopedToken = tokens.mint("tenant_001", null, "project_001", "task_ops", "viewer",
                List.of(DatahubFixtures.OPS_KB), Duration.ofMinutes(5));
        Map<String, Object> response = dispatcher.invoke("Bearer " + scopedToken,
                "inloe_data_query", params);
        assertThat(response).containsEntry("tool", "inloe_data_query");
        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) response.get("result");
        assertThat(result).containsEntry("source", "datahub").containsEntry("total", 2L);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> detail = ArgumentCaptor.forClass(Map.class);
        verify(persistence).recordAudit(eq("tenant_001"), eq("task_001"), eq("AGENT"),
                eq("BID_TOOL_INVOKED"), eq("inloe_data_query"), detail.capture());
        assertThat(detail.getValue())
                .containsEntry("status", "DENIED")
                .containsEntry("errorCode", DatahubErrors.FORBIDDEN);
    }
}
