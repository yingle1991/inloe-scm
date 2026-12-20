package com.inloe.poc.bid.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.inloe.poc.config.InternalApiProperties;
import com.inloe.poc.persistence.TaskPersistence;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class BidToolDispatcherTest {

    private final TaskPersistence persistence = mock(TaskPersistence.class);
    private final InternalTokenService tokens =
            new InternalTokenService(new ObjectMapper(), new InternalApiProperties("dispatch-secret", 60));

    private final BidTool echo = new StubTool(new BidToolSpec("echo_tool", "回声", BidToolLevel.T1, "回显参数",
            List.of(BidToolParam.string("text", true, "文本"))), ctx ->
            Map.of("echo", "ok", "tenant", ctx.tenantId(), "userId", ctx.userId() == null ? "" : ctx.userId()));

    private final BidTool export = new StubTool(new BidToolSpec("export_tool", "导出", BidToolLevel.T4, "导出产物",
            List.of()), ctx -> Map.of("done", true));

    private final BidToolDispatcher dispatcher = new BidToolDispatcher(
            new BidToolRegistry(List.of(echo, export)),
            new BidToolValidator(), tokens, persistence);

    @Test
    void executesAndAuditsWithClaimsIdentity() {
        String token = tokens.mint("tenant_001", "project_001", "task_001", "viewer", Duration.ofMinutes(5));

        Map<String, Object> response = dispatcher.invoke("Bearer " + token, "echo_tool", Map.of("text", "hello"));

        assertThat(response).containsEntry("tool", "echo_tool")
                .containsEntry("schemaVersion", "bid-tools/v1");
        assertThat(response.get("result")).isEqualTo(Map.of("echo", "ok", "tenant", "tenant_001", "userId", ""));
        verify(persistence).recordAudit(eq("tenant_001"), eq("task_001"), eq("AGENT"),
                eq("BID_TOOL_INVOKED"), eq("echo_tool"), anyMap());
    }

    @Test
    void passesOptionalUserIdToToolContext() {
        String token = tokens.mint("tenant_001", null, "project_001", "task_ask", "viewer",
                "usr_supplier", null, Duration.ofMinutes(5));

        Map<String, Object> response = dispatcher.invoke("Bearer " + token, "echo_tool", Map.of("text", "hello"));

        assertThat(response.get("result")).isEqualTo(
                Map.of("echo", "ok", "tenant", "tenant_001", "userId", "usr_supplier"));
    }

    @Test
    void rejectsUnknownTool() {
        String token = tokens.mint("tenant_001", "project_001", "task_001", "admin", Duration.ofMinutes(5));

        assertThatThrownBy(() -> dispatcher.invoke("Bearer " + token, "drop_table", Map.of()))
                .isInstanceOfSatisfying(BidToolException.class, e -> {
                    assertThat(e.status()).isEqualTo(404);
                    assertThat(e.code()).isEqualTo(BidToolException.TOOL_NOT_FOUND);
                });
        verify(persistence, never()).recordAudit(any(), any(), any(), any(), any(), any());
    }

    @Test
    void rejectsMissingOrInvalidToken() {
        assertThatThrownBy(() -> dispatcher.invoke(null, "echo_tool", Map.of("text", "hi")))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.TOKEN_MISSING));
        assertThatThrownBy(() -> dispatcher.invoke("Basic abc", "echo_tool", Map.of("text", "hi")))
                .isInstanceOf(BidToolException.class);
        assertThatThrownBy(() -> dispatcher.invoke("Bearer v1.bad.sig", "echo_tool", Map.of("text", "hi")))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.TOKEN_INVALID));
    }

    @Test
    void enforcesRoleGateByLevel() {
        String analyst = tokens.mint("tenant_001", "project_001", "task_001", "analyst", Duration.ofMinutes(5));
        String admin = tokens.mint("tenant_001", "project_001", "task_001", "admin", Duration.ofMinutes(5));

        assertThatThrownBy(() -> dispatcher.invoke("Bearer " + analyst, "export_tool", Map.of()))
                .isInstanceOfSatisfying(BidToolException.class, e -> {
                    assertThat(e.status()).isEqualTo(403);
                    assertThat(e.code()).isEqualTo(BidToolException.FORBIDDEN);
                });
        assertThat(dispatcher.invoke("Bearer " + admin, "export_tool", Map.of()))
                .containsEntry("tool", "export_tool");
    }

    @Test
    void invalidParamIsAuditedAsError() {
        String token = tokens.mint("tenant_001", "project_001", "task_001", "viewer", Duration.ofMinutes(5));

        assertThatThrownBy(() -> dispatcher.invoke("Bearer " + token, "echo_tool", Map.of("nope", 1)))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.PARAM_UNKNOWN));
        verify(persistence).recordAudit(eq("tenant_001"), eq("task_001"), eq("AGENT"),
                eq("BID_TOOL_INVOKED"), eq("echo_tool"), anyMap());
    }

    @Test
    void schemaIsExportedWithLevelsAndParams() {
        String token = tokens.mint("tenant_001", "project_001", "task_001", "viewer", Duration.ofMinutes(5));

        Map<String, Object> schema = dispatcher.schema("Bearer " + token);

        assertThat(schema).containsEntry("schemaVersion", "bid-tools/v1").containsEntry("toolCount", 2);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> tools = (List<Map<String, Object>>) schema.get("tools");
        assertThat(tools).extracting(t -> t.get("name")).containsExactly("echo_tool", "export_tool");
    }

    private interface Body {
        Map<String, Object> run(BidToolContext ctx);
    }

    private static final class StubTool implements BidTool {
        private final BidToolSpec spec;
        private final Body body;

        private StubTool(BidToolSpec spec, Body body) {
            this.spec = spec;
            this.body = body;
        }

        @Override
        public BidToolSpec spec() {
            return spec;
        }

        @Override
        public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
            return body.run(context);
        }
    }
}
