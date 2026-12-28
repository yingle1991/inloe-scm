package com.inloe.poc.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inloe.poc.auth.LogoutAuditHandler;
import com.inloe.poc.auth.PilotAuthProperties;
import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.auth.SecurityConfig;
import com.inloe.poc.org.Org;
import com.inloe.poc.org.OrgException;
import com.inloe.poc.org.OrgRepository;
import com.inloe.poc.persistence.TaskPersistence;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = AdminOrgController.class)
@Import({SecurityConfig.class, GatewayExceptionHandler.class})
@EnableConfigurationProperties(PilotAuthProperties.class)
class AdminOrgControllerTest {

    private static final String BASE = "/api/admin/orgs";

    @Autowired
    private MockMvc mvc;

    @MockBean
    private OrgRepository orgs;

    @MockBean
    private TaskPersistence persistence;

    @MockBean
    private LogoutAuditHandler logoutAuditHandler;

    @Test
    void requiresAuthentication() throws Exception {
        mvc.perform(get(BASE)).andExpect(status().isUnauthorized());
    }

    @Test
    void nonAdminCannotListOrgs() throws Exception {
        mvc.perform(get(BASE).with(user(principal("SUBMITTER"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
        verify(orgs, never()).list(anyString());
    }

    @Test
    void adminListsOrgsWithUserCount() throws Exception {
        Org root = org("org_root", null, "ROOT", "集团总部", "/org_root/", 1, 0);
        Org child = org("org_a", "org_root", "A001", "盾石信息", "/org_root/org_a/", 2, 10);
        when(orgs.list("tenant_001")).thenReturn(List.of(root, child));
        when(orgs.userCounts("tenant_001")).thenReturn(Map.of("org_root", 3L, "org_a", 2L));

        mvc.perform(get(BASE).with(user(principal("ADMIN"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orgs.length()").value(2))
                .andExpect(jsonPath("$.orgs[0].code").value("ROOT"))
                .andExpect(jsonPath("$.orgs[0].userCount").value(3))
                .andExpect(jsonPath("$.orgs[0].parentId").doesNotExist())
                .andExpect(jsonPath("$.orgs[1].code").value("A001"))
                .andExpect(jsonPath("$.orgs[1].parentId").value("org_root"))
                .andExpect(jsonPath("$.orgs[1].userCount").value(2));
        verify(orgs).ensureRoot("tenant_001");
        verify(orgs, never()).userCount(anyString(), anyString());
    }

    @Test
    void adminCreatesOrgWithAudit() throws Exception {
        when(orgs.findByCode("tenant_001", "A001")).thenReturn(Optional.empty());
        Org created = org("org_a", "org_root", "A001", "盾石信息", "/org_root/org_a/", 2, 5);
        when(orgs.create("tenant_001", "org_root", "A001", "盾石信息", 5)).thenReturn(created);

        mvc.perform(post(BASE)
                        .with(user(principal("ADMIN")))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"parentId\":\"org_root\",\"code\":\"A001\","
                                + "\"name\":\"盾石信息\",\"sortNo\":5}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.orgId").value("org_a"));

        verify(orgs).ensureRoot("tenant_001");
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> detail = ArgumentCaptor.forClass(Map.class);
        verify(persistence).recordAudit(eq("tenant_001"), eq("usr_admin"), eq("HUMAN"),
                eq("ORG_CREATED"), eq("org_a"), detail.capture());
        assertThat(detail.getValue()).containsEntry("name", "盾石信息")
                .containsEntry("code", "A001")
                .containsEntry("parentId", "org_root");
    }

    @Test
    void createBlankNameReturns400WithoutAudit() throws Exception {
        mvc.perform(post(BASE)
                        .with(user(principal("ADMIN")))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"parentId\":\"org_root\",\"code\":\"A001\",\"name\":\"  \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("BAD_REQUEST"))
                .andExpect(jsonPath("$.error.message").value("组织名称不能为空"));
        verify(orgs, never()).create(anyString(), any(), anyString(), anyString(), anyInt());
        verify(persistence, never()).recordAudit(anyString(), anyString(), anyString(), anyString(),
                anyString(), any());
    }

    @Test
    void createDuplicateCodeReturns400WithoutAudit() throws Exception {
        when(orgs.findByCode("tenant_001", "A001"))
                .thenReturn(Optional.of(org("org_a", "org_root", "A001", "盾石信息",
                        "/org_root/org_a/", 2, 0)));

        mvc.perform(post(BASE)
                        .with(user(principal("ADMIN")))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"parentId\":\"org_root\",\"code\":\"A001\",\"name\":\"重复组织\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.message").value("组织编码已存在"));
        verify(orgs, never()).create(anyString(), any(), anyString(), anyString(), anyInt());
        verify(persistence, never()).recordAudit(anyString(), anyString(), anyString(), anyString(),
                anyString(), any());
    }

    @Test
    void nonAdminCannotCreateOrg() throws Exception {
        mvc.perform(post(BASE)
                        .with(user(principal("ANALYST")))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"parentId\":\"org_root\",\"code\":\"A001\",\"name\":\"盾石信息\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.message").value("组织机构仅管理员可维护"));
        verify(orgs, never()).create(anyString(), any(), anyString(), anyString(), anyInt());
    }

    @Test
    void adminUpdatesOrgWithAudit() throws Exception {
        mvc.perform(put(BASE + "/org_a")
                        .with(user(principal("ADMIN")))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"parentId\":\"org_root\",\"name\":\"盾石信息\","
                                + "\"sortNo\":8,\"status\":\"disabled\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.updated").value(true))
                .andExpect(jsonPath("$.orgId").value("org_a"));

        verify(orgs).update("tenant_001", "org_a", "org_root", "盾石信息", 8, "DISABLED");
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> detail = ArgumentCaptor.forClass(Map.class);
        verify(persistence).recordAudit(eq("tenant_001"), eq("usr_admin"), eq("HUMAN"),
                eq("ORG_UPDATED"), eq("org_a"), detail.capture());
        assertThat(detail.getValue()).containsEntry("name", "盾石信息")
                .containsEntry("status", "DISABLED")
                .containsEntry("parentId", "org_root");
    }

    @Test
    void updateInvalidStatusReturns400WithoutAudit() throws Exception {
        mvc.perform(put(BASE + "/org_a")
                        .with(user(principal("ADMIN")))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"parentId\":\"org_root\",\"name\":\"盾石信息\",\"status\":\"BAD\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.message").value("状态只能是 ACTIVE 或 DISABLED"));
        verify(orgs, never()).update(anyString(), anyString(), any(), anyString(), anyInt(), anyString());
        verify(persistence, never()).recordAudit(anyString(), anyString(), anyString(), anyString(),
                anyString(), any());
    }

    @Test
    void updatePropagatesOrgExceptionAs400() throws Exception {
        org.mockito.Mockito.doThrow(new OrgException("不能把组织挂到自己的下级下面"))
                .when(orgs).update("tenant_001", "org_a", "org_b", "盾石信息", 0, "ACTIVE");

        mvc.perform(put(BASE + "/org_a")
                        .with(user(principal("ADMIN")))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"parentId\":\"org_b\",\"name\":\"盾石信息\",\"status\":\"ACTIVE\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.message").value("不能把组织挂到自己的下级下面"));
        verify(persistence, never()).recordAudit(anyString(), anyString(), anyString(), anyString(),
                anyString(), any());
    }

    @Test
    void adminDeletesOrgWithAudit() throws Exception {
        mvc.perform(delete(BASE + "/org_a")
                        .with(user(principal("ADMIN")))
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deleted").value(true))
                .andExpect(jsonPath("$.orgId").value("org_a"));

        verify(orgs).delete("tenant_001", "org_a");
        verify(persistence).recordAudit("tenant_001", "usr_admin", "HUMAN",
                "ORG_DELETED", "org_a", Map.of());
    }

    @Test
    void deleteRootReturns400WithoutAudit() throws Exception {
        org.mockito.Mockito.doThrow(new OrgException("根组织不能删除"))
                .when(orgs).delete("tenant_001", "org_root");

        mvc.perform(delete(BASE + "/org_root")
                        .with(user(principal("ADMIN")))
                        .with(csrf()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.message").value("根组织不能删除"));
        verify(persistence, never()).recordAudit(anyString(), anyString(), anyString(), anyString(),
                anyString(), any());
    }

    @Test
    void nonAdminCannotDeleteOrg() throws Exception {
        mvc.perform(delete(BASE + "/org_a")
                        .with(user(principal("SUBMITTER")))
                        .with(csrf()))
                .andExpect(status().isForbidden());
        verify(orgs, never()).delete(anyString(), anyString());
    }

    private static Org org(String orgId, String parentId, String code, String name, String path,
            int depth, int sortNo) {
        return new Org(orgId, "tenant_001", parentId, code, name, path, depth, sortNo, "ACTIVE",
                LocalDateTime.of(2026, 12, 1, 9, 0));
    }

    private static PilotUserPrincipal principal(String role) {
        return new PilotUserPrincipal("usr_" + role.toLowerCase(), "tester", "hash", "测试用户",
                "tenant_001", "project_001", role, true, (Instant) null);
    }
}
