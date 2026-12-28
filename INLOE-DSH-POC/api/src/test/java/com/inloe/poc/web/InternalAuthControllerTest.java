package com.inloe.poc.web;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inloe.poc.auth.AuthTokenService;
import com.inloe.poc.auth.TokenLoginException;
import com.inloe.poc.config.InternalApiProperties;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class InternalAuthControllerTest {

    private static final String CALLER_SECRET = "internal-caller-secret";

    private final AuthTokenService tokens = mock(AuthTokenService.class);

    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(
            new InternalAuthController(tokens, new InternalApiProperties(CALLER_SECRET, 60))).build();

    private final MockMvc unconfigured = MockMvcBuilders.standaloneSetup(
            new InternalAuthController(tokens, new InternalApiProperties(null, 60))).build();

    @Test
    void trustedCallerGetsIdentityForValidToken() throws Exception {
        Map<String, Object> identity = new LinkedHashMap<>();
        identity.put("username", "admin1");
        identity.put("role", "ADMIN");
        when(tokens.verify("raw-token")).thenReturn(new AuthTokenService.VerifyResult(
                identity, List.of("admin"), 3600, Instant.parse("2026-12-20T08:00:00Z")));

        mvc.perform(post("/internal/auth/verify")
                        .header(InternalAuthController.CALLER_HEADER, CALLER_SECRET)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"raw-token\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true))
                .andExpect(jsonPath("$.identity.username").value("admin1"))
                .andExpect(jsonPath("$.permissions[0]").value("admin"))
                .andExpect(jsonPath("$.session.expires_in").value(3600))
                .andExpect(jsonPath("$.session.expires_at").value("2026-12-20T08:00:00Z"));

        verify(tokens).verify("raw-token");
    }

    @Test
    void missingCallerCredentialIsRejectedWithoutCheckingUserToken() throws Exception {
        mvc.perform(post("/internal/auth/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"raw-token\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("INTERNAL_TOKEN_MISSING"));

        verifyNoInteractions(tokens);
    }

    @Test
    void wrongCallerCredentialIsRejectedWithoutCheckingUserToken() throws Exception {
        mvc.perform(post("/internal/auth/verify")
                        .header(InternalAuthController.CALLER_HEADER, "not-the-secret")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"raw-token\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("INTERNAL_TOKEN_INVALID"));

        verifyNoInteractions(tokens);
    }

    @Test
    void unconfiguredCallerSecretReturns503() throws Exception {
        unconfigured.perform(post("/internal/auth/verify")
                        .header(InternalAuthController.CALLER_HEADER, CALLER_SECRET)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"raw-token\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error.code").value("AUTH_UNAVAILABLE"));

        verifyNoInteractions(tokens);
    }

    @Test
    void invalidUserTokenIsReportedAsTokenInvalid() throws Exception {
        when(tokens.verify("unknown-token"))
                .thenThrow(new TokenLoginException(401, "TOKEN_INVALID", "登录已失效，请重新登录"));

        mvc.perform(post("/internal/auth/verify")
                        .header(InternalAuthController.CALLER_HEADER, CALLER_SECRET)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"unknown-token\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("TOKEN_INVALID"));
    }

    @Test
    void blankUserTokenRejectedByValidation() throws Exception {
        mvc.perform(post("/internal/auth/verify")
                        .header(InternalAuthController.CALLER_HEADER, CALLER_SECRET)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"\"}"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(tokens);
    }
}
