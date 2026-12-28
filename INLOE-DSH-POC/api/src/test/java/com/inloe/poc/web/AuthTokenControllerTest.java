package com.inloe.poc.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inloe.poc.auth.AuthTokenService;
import com.inloe.poc.auth.LogoutAuditHandler;
import com.inloe.poc.auth.PilotAuthProperties;
import com.inloe.poc.auth.TokenLoginException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/** 令牌登录接口：不依赖 CSRF、不创建浏览器会话，错误体与既有 API 一致。 */
@WebMvcTest(controllers = AuthTokenController.class)
@Import(com.inloe.poc.auth.SecurityConfig.class)
@EnableConfigurationProperties(PilotAuthProperties.class)
class AuthTokenControllerTest {

    @Autowired
    private MockMvc mvc;

    @MockBean
    private AuthTokenService tokens;

    @MockBean
    private LogoutAuditHandler logoutAuditHandler;

    @Test
    void loginReturnsCompatiblePayloadWithoutCsrfOrSession() throws Exception {
        Map<String, Object> identity = new LinkedHashMap<>();
        identity.put("username", "admin1");
        identity.put("user_id", "usr_1");
        identity.put("name", "管理员");
        identity.put("dept", "研发部");
        identity.put("role", "ADMIN");
        identity.put("tenant_id", "tenant_001");
        identity.put("project_id", "project_001");
        when(tokens.login("admin1", "secret", "inloe"))
                .thenReturn(new AuthTokenService.LoginResult(
                        identity, List.of("admin"), "raw-token", 28800));

        MvcResult result = mvc.perform(post("/api/auth/token/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"admin1\",\"password\":\"secret\",\"app\":\"inloe\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true))
                .andExpect(jsonPath("$.identity.username").value("admin1"))
                .andExpect(jsonPath("$.identity.user_id").value("usr_1"))
                .andExpect(jsonPath("$.identity.name").value("管理员"))
                .andExpect(jsonPath("$.identity.dept").value("研发部"))
                .andExpect(jsonPath("$.identity.role").value("ADMIN"))
                .andExpect(jsonPath("$.identity.tenant_id").value("tenant_001"))
                .andExpect(jsonPath("$.identity.project_id").value("project_001"))
                .andExpect(jsonPath("$.permissions[0]").value("admin"))
                .andExpect(jsonPath("$.session.token").value("raw-token"))
                .andExpect(jsonPath("$.session.expires_in").value(28800))
                .andReturn();

        assertThat(result.getRequest().getSession(false)).isNull();
    }

    @Test
    void mapsBadCredentialsTo401Json() throws Exception {
        assertRejected(new TokenLoginException(401, "BAD_CREDENTIALS", "账号或密码错误"),
                401, "BAD_CREDENTIALS");
    }

    @Test
    void mapsLockedAccountTo401Json() throws Exception {
        assertRejected(new TokenLoginException(401, "ACCOUNT_LOCKED", "账号已临时锁定，请稍后再试"),
                401, "ACCOUNT_LOCKED");
    }

    @Test
    void mapsDisabledAccountTo401Json() throws Exception {
        assertRejected(new TokenLoginException(401, "ACCOUNT_DISABLED", "账号已停用"),
                401, "ACCOUNT_DISABLED");
    }

    @Test
    void mapsNoPermissionTo403Json() throws Exception {
        assertRejected(new TokenLoginException(403, "NO_APP_PERMISSION", "该账号未获得 Inloe 权限"),
                403, "NO_APP_PERMISSION");
    }

    @Test
    void blankUsernameRejectedByValidation() throws Exception {
        mvc.perform(post("/api/auth/token/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"\",\"password\":\"secret\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void verifyReturnsIdentityPermissionsAndExpiry() throws Exception {
        Map<String, Object> identity = new LinkedHashMap<>();
        identity.put("username", "admin1");
        identity.put("role", "ADMIN");
        when(tokens.verify("raw-token")).thenReturn(new AuthTokenService.VerifyResult(
                identity, List.of("viewer"), 3600, Instant.parse("2026-12-20T08:00:00Z")));

        mvc.perform(post("/api/auth/token/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"raw-token\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true))
                .andExpect(jsonPath("$.identity.username").value("admin1"))
                .andExpect(jsonPath("$.identity.role").value("ADMIN"))
                .andExpect(jsonPath("$.permissions[0]").value("viewer"))
                .andExpect(jsonPath("$.session.expires_in").value(3600))
                .andExpect(jsonPath("$.session.expires_at").value("2026-12-20T08:00:00Z"))
                .andExpect(jsonPath("$.session.token").doesNotExist());
    }

    @Test
    void mapsInvalidTokenTo401Json() throws Exception {
        when(tokens.verify("raw-token"))
                .thenThrow(new TokenLoginException(401, "TOKEN_INVALID", "登录已失效，请重新登录"));

        mvc.perform(post("/api/auth/token/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"raw-token\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("TOKEN_INVALID"))
                .andExpect(jsonPath("$.error.message").value("登录已失效，请重新登录"));
    }

    @Test
    void logoutReturnsOkWithoutSession() throws Exception {
        MvcResult result = mvc.perform(post("/api/auth/token/logout")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"raw-token\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true))
                .andReturn();

        verify(tokens).logout("raw-token");
        assertThat(result.getRequest().getSession(false)).isNull();
    }

    @Test
    void blankTokenRejectedByValidation() throws Exception {
        mvc.perform(post("/api/auth/token/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/auth/token/logout")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(tokens);
    }

    private void assertRejected(TokenLoginException error, int status, String code) throws Exception {
        when(tokens.login(any(), any(), any())).thenThrow(error);
        mvc.perform(post("/api/auth/token/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"admin1\",\"password\":\"secret\",\"app\":\"inloe\"}"))
                .andExpect(status().is(status))
                .andExpect(jsonPath("$.error.code").value(code))
                .andExpect(jsonPath("$.error.message").value(error.getMessage()));
    }
}
