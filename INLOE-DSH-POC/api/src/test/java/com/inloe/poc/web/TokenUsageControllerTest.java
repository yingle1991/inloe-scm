package com.inloe.poc.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inloe.poc.auth.LogoutAuditHandler;
import com.inloe.poc.auth.PilotAuthProperties;
import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.auth.SecurityConfig;
import com.inloe.poc.persistence.TaskPersistence;
import com.inloe.poc.token.TokenUsageDtos;
import com.inloe.poc.token.TokenUsageException;
import com.inloe.poc.token.TokenUsageService;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = TokenUsageController.class)
@Import({SecurityConfig.class, GatewayExceptionHandler.class})
@EnableConfigurationProperties(PilotAuthProperties.class)
class TokenUsageControllerTest {

    private static final String BASE = "/api/token-usage";

    @Autowired
    private MockMvc mvc;

    @MockBean
    private TokenUsageService service;

    @MockBean
    private TaskPersistence persistence;

    @MockBean
    private LogoutAuditHandler logoutAuditHandler;

    @Test
    void reportRequiresAuthentication() throws Exception {
        mvc.perform(post(BASE + "/report")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"items\":[]}"))
                .andExpect(status().isUnauthorized());
        verify(service, never()).reportForUser(any(), any());
    }

    @Test
    void nonAdminUserCanReportOwnUsage() throws Exception {
        when(service.reportForUser(any(), any()))
                .thenReturn(new TokenUsageDtos.IngestResult(1, 1, 0));

        mvc.perform(post(BASE + "/report")
                        .with(user(principal("ANALYST")))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"items\":[{\"source\":\"dsh_web\",\"providerId\":\"a100\","
                                + "\"model\":\"m1\",\"inputTokens\":100,\"outputTokens\":20,"
                                + "\"eventKey\":\"e1\"}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.received").value(1))
                .andExpect(jsonPath("$.inserted").value(1))
                .andExpect(jsonPath("$.duplicates").value(0));

        ArgumentCaptor<TokenUsageDtos.UsageBatchRequest> request =
                ArgumentCaptor.forClass(TokenUsageDtos.UsageBatchRequest.class);
        verify(service).reportForUser(any(PilotUserPrincipal.class), request.capture());
        assertThat(request.getValue().items()).hasSize(1);
        assertThat(request.getValue().items().get(0).providerId()).isEqualTo("a100");
    }

    @Test
    void reportSurfacesBusinessValidationError() throws Exception {
        when(service.reportForUser(any(), any()))
                .thenThrow(TokenUsageException.badRequest("第 1 条用量输入 token 不能为负数"));

        mvc.perform(post(BASE + "/report")
                        .with(user(principal("ANALYST")))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"items\":[]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("TOKEN_USAGE_INVALID"))
                .andExpect(jsonPath("$.error.message").value("第 1 条用量输入 token 不能为负数"));
    }

    @Test
    void nonAdminCannotReadOverviewRecordsOrPrices() throws Exception {
        mvc.perform(get(BASE + "/overview").with(user(principal("ANALYST"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"))
                .andExpect(jsonPath("$.error.message").value("Token 用量统计仅管理员可查看或维护"));
        mvc.perform(get(BASE + "/records").with(user(principal("ANALYST"))))
                .andExpect(status().isForbidden());
        mvc.perform(get(BASE + "/prices").with(user(principal("ANALYST"))))
                .andExpect(status().isForbidden());
        verify(service, never()).overview(any(), any());
        verify(service, never()).records(any(), any());
        verify(service, never()).listPrices(any());
    }

    @Test
    void adminReadsOverviewWithQueryParameters() throws Exception {
        when(service.overview(eq("tenant_001"), any())).thenReturn(Map.of(
                "from", "2026-12-01T00:00:00",
                "to", "2026-12-08T00:00:00",
                "groupBy", "model",
                "currency", "CNY",
                "summary", Map.of("calls", 3, "totalTokens", 1200),
                "groups", List.of()));

        mvc.perform(get(BASE + "/overview")
                        .param("from", "2026-12-01")
                        .param("to", "2026-12-07")
                        .param("source", "gateway_task")
                        .param("providerId", "a100")
                        .param("groupBy", "model")
                        .with(user(principal("ADMIN"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.groupBy").value("model"))
                .andExpect(jsonPath("$.summary.calls").value(3))
                .andExpect(jsonPath("$.summary.totalTokens").value(1200));

        ArgumentCaptor<TokenUsageDtos.UsageQuery> query =
                ArgumentCaptor.forClass(TokenUsageDtos.UsageQuery.class);
        verify(service).overview(eq("tenant_001"), query.capture());
        assertThat(query.getValue().source()).isEqualTo("gateway_task");
        assertThat(query.getValue().providerId()).isEqualTo("a100");
        assertThat(query.getValue().groupBy()).isEqualTo("model");
    }

    @Test
    void adminReadsRecordsPage() throws Exception {
        when(service.records(eq("tenant_001"), any())).thenReturn(Map.of(
                "items", List.of(Map.of("usageId", 9, "modelName", "m1")),
                "total", 12,
                "page", 2,
                "size", 5));

        mvc.perform(get(BASE + "/records")
                        .param("page", "2")
                        .param("size", "5")
                        .with(user(principal("ADMIN"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(12))
                .andExpect(jsonPath("$.page").value(2))
                .andExpect(jsonPath("$.items[0].modelName").value("m1"));

        ArgumentCaptor<TokenUsageDtos.UsageQuery> query =
                ArgumentCaptor.forClass(TokenUsageDtos.UsageQuery.class);
        verify(service).records(eq("tenant_001"), query.capture());
        assertThat(query.getValue().page()).isEqualTo(2);
        assertThat(query.getValue().size()).isEqualTo(5);
    }

    @Test
    void adminSavesPricesAndAudits() throws Exception {
        when(service.savePrices(eq("tenant_001"), eq("usr_admin"), any())).thenReturn(List.of(
                Map.of("providerId", "a100", "modelName", "m1", "configured", true)));

        mvc.perform(put(BASE + "/prices")
                        .with(user(principal("ADMIN")))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"items\":[{\"providerId\":\"a100\",\"modelName\":\"m1\","
                                + "\"inputPricePerMillion\":2,\"outputPricePerMillion\":8,"
                                + "\"cacheReadPricePerMillion\":0,\"cacheWritePricePerMillion\":0,"
                                + "\"currency\":\"CNY\"}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].providerId").value("a100"))
                .andExpect(jsonPath("$.items[0].configured").value(true));

        ArgumentCaptor<Map<String, Object>> detail = mapCaptor();
        verify(persistence).recordAudit(eq("tenant_001"), eq("usr_admin"), eq("HUMAN"),
                eq("TOKEN_PRICES_UPDATED"), eq("inloe_model_price"), detail.capture());
        assertThat(detail.getValue()).containsEntry("itemCount", 1);
    }

    @Test
    void invalidPriceReturns400WithoutSaveOrAudit() throws Exception {
        mvc.perform(put(BASE + "/prices")
                        .with(user(principal("ADMIN")))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"items\":[{\"providerId\":\"a100\",\"modelName\":\"m1\","
                                + "\"inputPricePerMillion\":-1}]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("TOKEN_USAGE_INVALID"));

        verify(service, never()).savePrices(any(), any(), any());
        verify(persistence, never()).recordAudit(any(), any(), any(), any(), any(), any());
    }

    @Test
    void adminReadsPriceList() throws Exception {
        when(service.listPrices("tenant_001")).thenReturn(List.of(
                Map.of("providerId", "a100", "displayName", "A100", "modelName", "m1",
                        "configured", false)));

        mvc.perform(get(BASE + "/prices").with(user(principal("ADMIN"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].providerId").value("a100"))
                .andExpect(jsonPath("$.items[0].configured").value(false));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static ArgumentCaptor<Map<String, Object>> mapCaptor() {
        return (ArgumentCaptor) ArgumentCaptor.forClass(Map.class);
    }

    private static PilotUserPrincipal principal(String role) {
        return new PilotUserPrincipal("usr_" + role.toLowerCase(), "tester", "hash", "测试用户",
                "tenant_001", "project_001", role, true, (Instant) null);
    }
}
