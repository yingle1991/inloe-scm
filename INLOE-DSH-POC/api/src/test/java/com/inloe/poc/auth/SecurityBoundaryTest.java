package com.inloe.poc.auth;

import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 安全边界：未登录 API 返回 401 JSON、页面跳登录、写请求缺少 CSRF 被拒。
 * 与 docs/W3-权限矩阵.md 的“认证与 CSRF”一节对应。
 */
@WebMvcTest(controllers = ProbeController.class)
@Import(SecurityConfig.class)
@EnableConfigurationProperties(PilotAuthProperties.class)
class SecurityBoundaryTest {

    @Autowired
    private MockMvc mvc;

    @MockBean
    private LogoutAuditHandler logoutAuditHandler;

    @MockBean
    private AuthTokenService authTokenService;

    @Test
    void unauthenticatedApiReturns401Json() throws Exception {
        mvc.perform(get("/api/probe"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith("application/json"))
                .andExpect(jsonPath("$.error.code").value("AUTH_REQUIRED"));
    }

    @Test
    void unauthenticatedPageRedirectsToLogin() throws Exception {
        mvc.perform(get("/probe-page"))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", "/login"));
    }

    @Test
    void unauthenticatedWriteWithoutCsrfReturns403() throws Exception {
        // CSRF 过滤器先于认证入口执行，匿名写请求缺 token 时为 403 而非 401
        mvc.perform(post("/api/probe"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
    }

    @Test
    void authenticatedWriteWithoutCsrfIsRejected() throws Exception {
        mvc.perform(post("/api/probe").with(user(principal("ADMIN"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
    }

    @Test
    void authenticatedWriteWithCsrfPasses() throws Exception {
        mvc.perform(post("/api/probe").with(user(principal("SUBMITTER"))).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true));
    }

    @Test
    void authenticatedReadPasses() throws Exception {
        mvc.perform(get("/api/probe").with(user(principal("APPROVER"))))
                .andExpect(status().isOk());
    }

    @Test
    void bearerTokenWriteWithoutCsrfPasses() throws Exception {
        when(authTokenService.authenticate("good-token"))
                .thenReturn(new AuthTokenService.TokenAuth(
                        principal("SUBMITTER"), List.of("viewer"), 3600, Instant.now().plusSeconds(3600)));

        mvc.perform(post("/api/probe").header("Authorization", "Bearer good-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true));
    }

    @Test
    void invalidBearerTokenReturns401Json() throws Exception {
        when(authTokenService.authenticate("bad-token"))
                .thenThrow(new TokenLoginException(401, "TOKEN_INVALID", "登录已失效，请重新登录"));

        mvc.perform(post("/api/probe").header("Authorization", "Bearer bad-token"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("TOKEN_INVALID"));
    }

    private static PilotUserPrincipal principal(String role) {
        return new PilotUserPrincipal(
                "usr_test", "tester", "hash", "测试用户", "tenant_001", "project_001", role, true, (Instant) null);
    }
}
