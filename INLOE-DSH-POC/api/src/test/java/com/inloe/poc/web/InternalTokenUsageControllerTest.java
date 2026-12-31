package com.inloe.poc.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inloe.poc.config.InternalApiProperties;
import com.inloe.poc.token.TokenUsageDtos;
import com.inloe.poc.token.TokenUsageException;
import com.inloe.poc.token.TokenUsageService;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class InternalTokenUsageControllerTest {

    private static final String CALLER_SECRET = "internal-caller-secret";
    private static final String PATH = "/internal/token-usage/ingest";

    private final TokenUsageService service = mock(TokenUsageService.class);

    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new InternalTokenUsageController(
            service, new InternalApiProperties(CALLER_SECRET, 60))).build();

    private final MockMvc unconfigured = MockMvcBuilders.standaloneSetup(new InternalTokenUsageController(
            service, new InternalApiProperties(null, 60))).build();

    @Test
    void trustedCallerIngestsUsage() throws Exception {
        when(service.ingestInternal(any())).thenReturn(new TokenUsageDtos.IngestResult(1, 1, 0));

        mvc.perform(post(PATH)
                        .header(InternalTokenUsageController.CALLER_HEADER, CALLER_SECRET)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"items\":[{\"source\":\"gateway_task\",\"tenantId\":\"tenant_001\","
                                + "\"providerId\":\"a100\",\"model\":\"m1\",\"inputTokens\":100,"
                                + "\"outputTokens\":20,\"eventKey\":\"gw-1\"}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.received").value(1))
                .andExpect(jsonPath("$.inserted").value(1))
                .andExpect(jsonPath("$.duplicates").value(0));

        verify(service).ingestInternal(any());
    }

    @Test
    void missingCallerCredentialIsRejected() throws Exception {
        mvc.perform(post(PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"items\":[]}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("INTERNAL_TOKEN_MISSING"));

        verifyNoInteractions(service);
    }

    @Test
    void wrongCallerCredentialIsRejected() throws Exception {
        mvc.perform(post(PATH)
                        .header(InternalTokenUsageController.CALLER_HEADER, "not-the-secret")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"items\":[]}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("INTERNAL_TOKEN_INVALID"));

        verifyNoInteractions(service);
    }

    @Test
    void unconfiguredCallerSecretReturns503() throws Exception {
        unconfigured.perform(post(PATH)
                        .header(InternalTokenUsageController.CALLER_HEADER, CALLER_SECRET)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"items\":[]}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error.code").value("AUTH_UNAVAILABLE"));

        verifyNoInteractions(service);
    }

    @Test
    void businessValidationErrorIsReturnedAsBadRequest() throws Exception {
        when(service.ingestInternal(any()))
                .thenThrow(TokenUsageException.badRequest("第 1 条用量缺少合法租户"));

        mvc.perform(post(PATH)
                        .header(InternalTokenUsageController.CALLER_HEADER, CALLER_SECRET)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"items\":[]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("TOKEN_USAGE_INVALID"))
                .andExpect(jsonPath("$.error.message").value("第 1 条用量缺少合法租户"));
    }
}
