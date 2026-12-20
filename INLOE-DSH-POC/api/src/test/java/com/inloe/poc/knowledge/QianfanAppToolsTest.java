package com.inloe.poc.knowledge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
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
import com.inloe.poc.knowledge.QianfanAppDtos.AppRunResponse;
import com.inloe.poc.persistence.TaskPersistence;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class QianfanAppToolsTest {

    private final QianfanAppClient client = mock(QianfanAppClient.class);
    private final TaskPersistence persistence = mock(TaskPersistence.class);
    private final QianfanAppService service = new QianfanAppService(client, persistence);
    private final QianfanAppQueryTool tool = new QianfanAppQueryTool(service);
    private final BidToolContext scoped = new BidToolContext("tenant_001", "org_1", "project_001",
            "task_ops", "viewer", List.of("kb-only"));

    private static AppRunResponse response() {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("eventType", "DatabaseAgent");
        event.put("text", "共 2 条异常合同");
        Map<String, Object> ref = new LinkedHashMap<>();
        ref.put("title", "履约台账");
        return new AppRunResponse("req-1", "conv-1", "msg-1", "共 2 条异常合同",
                List.of(event), List.of(ref));
    }

    @Test
    void registersReadOnlyT1Tool() {
        assertThat(tool.spec().name()).isEqualTo("inloe_db_query");
        assertThat(tool.spec().level()).isEqualTo(BidToolLevel.T1);
        assertThat(tool.spec().level().minRole()).isEqualTo("viewer");
    }

    @Test
    void requiresBoundKnowledgeBaseContext() {
        BidToolContext unscoped = new BidToolContext("tenant_001", "project_001", "task_001",
                "viewer");
        assertThatThrownBy(() -> tool.execute(unscoped, Map.of("query", "异常合同")))
                .isInstanceOfSatisfying(BidToolException.class, e -> {
                    assertThat(e.code()).isEqualTo(BidToolException.FORBIDDEN);
                    assertThat(e.status()).isEqualTo(403);
                });
        verify(client, never()).ask(anyString());
    }

    @Test
    void queriesAppAndAuditsWithoutQueryText() {
        when(client.ask("信息公司异常合同明细")).thenReturn(response());

        Map<String, Object> result = tool.execute(scoped,
                Map.of("query", "  信息公司异常合同明细  "));

        assertThat(result)
                .containsEntry("source", "qianfan-database-app")
                .containsEntry("requestId", "req-1")
                .containsEntry("conversationId", "conv-1")
                .containsEntry("answer", "共 2 条异常合同");
        assertThat(result.get("events")).asList().hasSize(1);
        assertThat(result.get("references")).asList().hasSize(1);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> detail = ArgumentCaptor.forClass(Map.class);
        verify(persistence).recordAudit(eq("tenant_001"), eq("task_ops"), eq("AGENT"),
                eq("QIANFAN_DB_APP_QUERY"), eq("qianfan-database-app"), detail.capture());
        assertThat(detail.getValue())
                .containsEntry("result", "SUCCESS")
                .containsEntry("queryLength", 10)
                .containsEntry("answerLength", 9)
                .containsEntry("eventCount", 1)
                .containsEntry("referenceCount", 1)
                .doesNotContainKey("query");
    }

    @Test
    void mapsUnavailableAndTimeoutErrors() {
        doThrow(QianfanAppException.unavailable("未配置")).when(client).ask(anyString());
        assertThatThrownBy(() -> tool.execute(scoped, Map.of("query", "异常合同")))
                .isInstanceOfSatisfying(BidToolException.class, e -> {
                    assertThat(e.code()).isEqualTo(QianfanAppException.UNAVAILABLE);
                    assertThat(e.status()).isEqualTo(503);
                });

        doThrow(QianfanAppException.timeout("超时")).when(client).ask(anyString());
        assertThatThrownBy(() -> tool.execute(scoped, Map.of("query", "异常合同")))
                .isInstanceOfSatisfying(BidToolException.class, e -> {
                    assertThat(e.code()).isEqualTo(QianfanAppException.TIMEOUT);
                    assertThat(e.status()).isEqualTo(504);
                });
    }

    @Test
    void dispatcherRejectsUnscopedTokenAndAllowsScopedToken() {
        when(client.ask("经营异常合同")).thenReturn(response());
        InternalTokenService tokens = new InternalTokenService(new ObjectMapper(),
                new InternalApiProperties("db-tools-secret", 60));
        BidToolDispatcher dispatcher = new BidToolDispatcher(
                new BidToolRegistry(new ArrayList<BidTool>(List.of(tool))),
                new BidToolValidator(), tokens, persistence);
        String unscopedToken = tokens.mint("tenant_001", "project_001", "task_001", "viewer",
                Duration.ofMinutes(5));
        assertThatThrownBy(() -> dispatcher.invoke("Bearer " + unscopedToken, "inloe_db_query",
                Map.of("query", "经营异常合同")))
                .isInstanceOfSatisfying(BidToolException.class, e -> {
                    assertThat(e.code()).isEqualTo(BidToolException.FORBIDDEN);
                    assertThat(e.status()).isEqualTo(403);
                });
        verify(client, never()).ask(anyString());

        String scopedToken = tokens.mint("tenant_001", null, "project_001", "task_ops", "viewer",
                List.of("kb-only"), Duration.ofMinutes(5));
        Map<String, Object> response = dispatcher.invoke("Bearer " + scopedToken, "inloe_db_query",
                Map.of("query", "经营异常合同"));
        assertThat(response).containsEntry("tool", "inloe_db_query");
        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) response.get("result");
        assertThat(result).containsEntry("source", "qianfan-database-app")
                .containsEntry("answer", "共 2 条异常合同");

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> deniedDetail = ArgumentCaptor.forClass(Map.class);
        verify(persistence).recordAudit(eq("tenant_001"), eq("task_001"), eq("AGENT"),
                eq("BID_TOOL_INVOKED"), eq("inloe_db_query"), deniedDetail.capture());
        assertThat(deniedDetail.getValue())
                .containsEntry("status", "DENIED")
                .containsEntry("errorCode", BidToolException.FORBIDDEN);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> detail = ArgumentCaptor.forClass(Map.class);
        verify(persistence).recordAudit(eq("tenant_001"), eq("task_ops"), eq("AGENT"),
                eq("BID_TOOL_INVOKED"), eq("inloe_db_query"), detail.capture());
        assertThat(detail.getValue())
                .containsEntry("status", "OK")
                .containsEntry("level", "T1")
                .containsEntry("paramKeys", "query")
                .doesNotContainKey("query");
    }
}
