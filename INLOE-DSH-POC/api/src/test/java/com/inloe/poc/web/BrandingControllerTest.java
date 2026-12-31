package com.inloe.poc.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inloe.poc.auth.LogoutAuditHandler;
import com.inloe.poc.auth.PilotAuthProperties;
import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.auth.SecurityConfig;
import com.inloe.poc.persistence.TaskPersistence;
import java.time.Instant;
import java.time.LocalDateTime;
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

@WebMvcTest(controllers = BrandingController.class)
@Import({SecurityConfig.class, GatewayExceptionHandler.class})
@EnableConfigurationProperties(PilotAuthProperties.class)
class BrandingControllerTest {

    private static final String PUBLIC = "/api/branding";
    private static final String ADMIN = "/api/admin/branding";

    @Autowired
    private MockMvc mvc;

    @MockBean
    private BrandingStore store;

    @MockBean
    private TaskPersistence persistence;

    @MockBean
    private LogoutAuditHandler logoutAuditHandler;

    @Test
    void publicBrandingIsAnonymousWithNoStore() throws Exception {
        when(store.get()).thenReturn(BrandingStore.defaults());
        mvc.perform(get(PUBLIC))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.brandName").value("INLOE"))
                .andExpect(jsonPath("$.logoText").value("IN"))
                .andExpect(jsonPath("$.brandSubtitle").value("招投标管理端"))
                .andExpect(jsonPath("$.loginTitle").value("登录管理端"));
    }

    @Test
    void adminReadRequiresAuthentication() throws Exception {
        mvc.perform(get(ADMIN)).andExpect(status().isUnauthorized());
    }

    @Test
    void nonAdminCannotReadOrSave() throws Exception {
        mvc.perform(get(ADMIN).with(user(principal("ANALYST"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
        mvc.perform(put(ADMIN)
                        .with(user(principal("ANALYST")))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"brandName\":\"X\",\"logoText\":\"X\",\"loginTitle\":\"X\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.message").value("品牌配置仅管理员可维护"));
        verify(store, never()).save(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void adminSavesBrandingAndAudits() throws Exception {
        BrandingStore.Branding saved = new BrandingStore.Branding(
                "金隅招采", "JY", "招采管理端", "欢迎登录", "集团统一招采平台", "金隅招采管理端",
                "usr_admin", LocalDateTime.of(2026, 12, 28, 10, 0));
        when(store.save("金隅招采", "JY", "招采管理端", "欢迎登录", "集团统一招采平台", "金隅招采管理端",
                "usr_admin")).thenReturn(saved);

        mvc.perform(put(ADMIN)
                        .with(user(principal("ADMIN")))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"brandName\":\" 金隅招采 \",\"logoText\":\"JY\","
                                + "\"brandSubtitle\":\"招采管理端\",\"loginTitle\":\"欢迎登录\","
                                + "\"loginSubtitle\":\"集团统一招采平台\","
                                + "\"documentTitle\":\"金隅招采管理端\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.brandName").value("金隅招采"))
                .andExpect(jsonPath("$.logoText").value("JY"))
                .andExpect(jsonPath("$.updatedBy").value("usr_admin"))
                .andExpect(jsonPath("$.updatedAt").value("2026-12-28T10:00"));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> detail = ArgumentCaptor.forClass(Map.class);
        verify(persistence).recordAudit(eq("tenant_001"), eq("usr_admin"), eq("HUMAN"),
                eq("BRANDING_UPDATED"), eq("inloe_system_branding"), detail.capture());
        assertThat(detail.getValue()).containsEntry("brandName", "金隅招采")
                .containsEntry("brandSubtitle", "招采管理端");
    }

    @Test
    void blankRequiredFieldReturns400WithoutSave() throws Exception {
        mvc.perform(put(ADMIN)
                        .with(user(principal("ADMIN")))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"brandName\":\"  \",\"logoText\":\"IN\",\"loginTitle\":\"登录\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("BAD_REQUEST"))
                .andExpect(jsonPath("$.error.message").value("品牌名称不能为空"));
        verify(store, never()).save(any(), any(), any(), any(), any(), any(), any());
        verify(persistence, never()).recordAudit(anyString(), anyString(), anyString(), anyString(),
                anyString(), any());
    }

    @Test
    void overlongFieldReturns400() throws Exception {
        String longLogo = "A".repeat(17);
        mvc.perform(put(ADMIN)
                        .with(user(principal("ADMIN")))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"brandName\":\"INLOE\",\"logoText\":\"" + longLogo
                                + "\",\"loginTitle\":\"登录\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.message").value("Logo 文字过长（最多 16 字符）"));
        verify(store, never()).save(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void controlCharacterReturns400() throws Exception {
        mvc.perform(put(ADMIN)
                        .with(user(principal("ADMIN")))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"brandName\":\"IN\\nLOE\",\"logoText\":\"IN\",\"loginTitle\":\"登录\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.message").value("品牌名称不能包含控制字符"));
        verify(store, never()).save(any(), any(), any(), any(), any(), any(), any());
    }

    private static PilotUserPrincipal principal(String role) {
        return new PilotUserPrincipal("usr_" + role.toLowerCase(), "tester", "hash", "测试用户",
                "tenant_001", "project_001", role, true, (Instant) null);
    }
}
