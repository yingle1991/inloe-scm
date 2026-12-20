package com.inloe.poc.web;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inloe.poc.auth.LogoutAuditHandler;
import com.inloe.poc.auth.PilotAuthProperties;
import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.auth.SecurityConfig;
import com.inloe.poc.gateway.AgentGatewayClient;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.client.RestClientException;

@WebMvcTest(controllers = DigitalEmployeeController.class)
@Import({SecurityConfig.class, GatewayExceptionHandler.class})
@EnableConfigurationProperties(PilotAuthProperties.class)
class DigitalEmployeeControllerTest {

    @Autowired
    private MockMvc mvc;

    @MockBean
    private AgentGatewayClient gateway;

    @MockBean
    private LogoutAuditHandler logoutAuditHandler;

    @Test
    void listsGatewayProfilesForLoggedInUser() throws Exception {
        when(gateway.listProfiles("tenant_001")).thenReturn(Map.of("profiles", List.of(
                Map.of("agentProfile", "sol-legal-contract-assistant",
                        "family", "solution",
                        "label", "企业法律合同审查助手",
                        "taskType", "sol-legal-contract-assistant"))));

        mvc.perform(get("/api/digital-employees").with(user(principal("SUBMITTER"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.profiles.length()").value(1))
                .andExpect(jsonPath("$.profiles[0].agentProfile").value("sol-legal-contract-assistant"))
                .andExpect(jsonPath("$.profiles[0].family").value("solution"));
        verify(gateway).listProfiles("tenant_001");
    }

    @Test
    void requiresAuthentication() throws Exception {
        mvc.perform(get("/api/digital-employees")).andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsMalformedGatewayResponse() throws Exception {
        when(gateway.listProfiles(anyString())).thenReturn(Map.of("profiles", "invalid"));

        mvc.perform(get("/api/digital-employees").with(user(principal("ADMIN"))))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.error.code").value("GW_BAD_RESPONSE"));
    }

    @Test
    void mapsGatewayFailureToBadGateway() throws Exception {
        when(gateway.listProfiles(anyString())).thenThrow(new RestClientException("gateway down"));

        mvc.perform(get("/api/digital-employees").with(user(principal("ADMIN"))))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.error.code").value("GW_UNREACHABLE"));
    }

    private static PilotUserPrincipal principal(String role) {
        return new PilotUserPrincipal("usr_test", "tester", "hash", "测试用户",
                "tenant_001", "project_001", role, true, (Instant) null);
    }
}
