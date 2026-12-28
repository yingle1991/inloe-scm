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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inloe.poc.auth.LogoutAuditHandler;
import com.inloe.poc.auth.PilotAuthProperties;
import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.auth.SecurityConfig;
import com.inloe.poc.bid.BidProject;
import com.inloe.poc.bid.BidProjectRepository;
import com.inloe.poc.bid.BidProjectSummary;
import com.inloe.poc.org.Org;
import com.inloe.poc.org.OrgException;
import com.inloe.poc.org.OrgRepository;
import com.inloe.poc.org.UserAdminService;
import com.inloe.poc.persistence.TaskPersistence;
import java.time.Instant;
import java.time.LocalDateTime;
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

@WebMvcTest(controllers = AdminUserController.class)
@Import({SecurityConfig.class, GatewayExceptionHandler.class})
@EnableConfigurationProperties(PilotAuthProperties.class)
class AdminUserControllerTest {

    private static final String BASE = "/api/admin/users";

    @Autowired
    private MockMvc mvc;

    @MockBean
    private UserAdminService userAdmin;

    @MockBean
    private OrgRepository orgs;

    @MockBean
    private BidProjectRepository projects;

    @MockBean
    private TaskPersistence persistence;

    @MockBean
    private LogoutAuditHandler logoutAuditHandler;

    @Test
    void requiresAuthentication() throws Exception {
        mvc.perform(get(BASE)).andExpect(status().isUnauthorized());
    }

    @Test
    void nonAdminCannotListUsers() throws Exception {
        mvc.perform(get(BASE).with(user(principal("SUBMITTER"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
        verify(userAdmin, never()).list(anyString());
    }

    @Test
    void adminListsUsersWithOrgsAndBidderProjects() throws Exception {
        Org root = new Org("org_root", "tenant_001", null, "ROOT", "集团总部",
                "/org_root/", 1, 0, "ACTIVE", null);
        Org child = new Org("org_a", "tenant_001", "org_root", "A001", "盾石信息",
                "/org_root/org_a/", 2, 10, "ACTIVE", null);
        when(orgs.ensureRoot("tenant_001")).thenReturn("org_root");
        when(orgs.list("tenant_001")).thenReturn(List.of(root, child));
        when(userAdmin.list("tenant_001")).thenReturn(List.of(new UserAdminService.UserView(
                "usr_1", "alice", "爱丽丝", "SUBMITTER", "org_a", "盾石信息",
                null, "ACTIVE", "2026-12-20T08:00:00Z", List.of("org_root"))));
        when(projects.listSummaries("tenant_001", 200)).thenReturn(List.of(
                new BidProjectSummary(project("p1", "BIDDER", "示例投标项目"), 0, 0, 0),
                new BidProjectSummary(project("p2", "TENDERER", "示例招标项目"), 0, 0, 0)));

        mvc.perform(get(BASE).with(user(principal("ADMIN"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.users[0].username").value("alice"))
                .andExpect(jsonPath("$.users[0].grants[0]").value("org_root"))
                .andExpect(jsonPath("$.orgs[1].code").value("A001"))
                .andExpect(jsonPath("$.projects.length()").value(1))
                .andExpect(jsonPath("$.projects[0].projectId").value("p1"))
                .andExpect(jsonPath("$.roles.length()").value(5))
                .andExpect(jsonPath("$.currentUserId").value("usr_admin"));
        verify(orgs).ensureRoot("tenant_001");
    }

    @Test
    void adminCreatesUserWithAudit() throws Exception {
        when(userAdmin.create(eq("tenant_001"), any())).thenReturn("usr_new");

        mvc.perform(post(BASE)
                        .with(user(principal("ADMIN")))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"bob\",\"password\":\"secret-pass-123\","
                                + "\"displayName\":\"鲍勃\",\"role\":\"SUBMITTER\",\"orgId\":\"org_a\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.userId").value("usr_new"));

        ArgumentCaptor<UserAdminService.CreateRequest> request =
                ArgumentCaptor.forClass(UserAdminService.CreateRequest.class);
        verify(userAdmin).create(eq("tenant_001"), request.capture());
        assertThat(request.getValue().username()).isEqualTo("bob");
        assertThat(request.getValue().projectId()).isNull();
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> detail = ArgumentCaptor.forClass(Map.class);
        verify(persistence).recordAudit(eq("tenant_001"), eq("usr_admin"), eq("HUMAN"),
                eq("USER_CREATED"), eq("usr_new"), detail.capture());
        assertThat(detail.getValue()).containsEntry("username", "bob")
                .containsEntry("role", "SUBMITTER")
                .containsEntry("orgId", "org_a")
                .doesNotContainKey("password");
    }

    @Test
    void createValidationErrorReturns400WithoutAudit() throws Exception {
        when(userAdmin.create(eq("tenant_001"), any())).thenThrow(new OrgException("用户名已存在"));

        mvc.perform(post(BASE)
                        .with(user(principal("ADMIN")))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"alice\",\"password\":\"secret-pass-123\","
                                + "\"displayName\":\"爱丽丝\",\"role\":\"SUBMITTER\",\"orgId\":\"org_a\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.message").value("用户名已存在"));
        verify(persistence, never()).recordAudit(anyString(), anyString(), anyString(), anyString(),
                anyString(), any());
    }

    @Test
    void nonAdminCannotCreateUser() throws Exception {
        mvc.perform(post(BASE)
                        .with(user(principal("APPROVER")))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"bob\",\"password\":\"secret-pass-123\","
                                + "\"displayName\":\"鲍勃\",\"role\":\"SUBMITTER\",\"orgId\":\"org_a\"}"))
                .andExpect(status().isForbidden());
        verify(userAdmin, never()).create(anyString(), any());
    }

    @Test
    void adminUpdatesUserWithGrantsAndPasswordResetAudit() throws Exception {
        mvc.perform(put(BASE + "/usr_1")
                        .with(user(principal("ADMIN")))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":\"爱丽丝\",\"role\":\"SUPPLIER\",\"orgId\":\"org_a\","
                                + "\"status\":\"ACTIVE\",\"newPassword\":\"new-secret-123\","
                                + "\"grants\":[\"org_root\"],\"projectId\":\"p1\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.updated").value(true));

        ArgumentCaptor<UserAdminService.UpdateRequest> request =
                ArgumentCaptor.forClass(UserAdminService.UpdateRequest.class);
        verify(userAdmin).update(eq("tenant_001"), eq("usr_admin"), eq("usr_1"), request.capture());
        assertThat(request.getValue().projectId()).isEqualTo("p1");
        assertThat(request.getValue().grants()).containsExactly("org_root");
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> detail = ArgumentCaptor.forClass(Map.class);
        verify(persistence).recordAudit(eq("tenant_001"), eq("usr_admin"), eq("HUMAN"),
                eq("USER_UPDATED"), eq("usr_1"), detail.capture());
        assertThat(detail.getValue()).containsEntry("role", "SUPPLIER")
                .containsEntry("status", "ACTIVE")
                .containsEntry("grants", 1)
                .containsEntry("passwordReset", true);
    }

    @Test
    void adminChangesUserStatusWithAudit() throws Exception {
        mvc.perform(post(BASE + "/usr_1/status")
                        .with(user(principal("ADMIN")))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"disabled\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DISABLED"));

        verify(userAdmin).setStatus("tenant_001", "usr_admin", "usr_1", "DISABLED");
        verify(persistence).recordAudit("tenant_001", "usr_admin", "HUMAN",
                "USER_STATUS_CHANGED", "usr_1", Map.of("status", "DISABLED"));
    }

    @Test
    void nonAdminCannotChangeStatus() throws Exception {
        mvc.perform(post(BASE + "/usr_1/status")
                        .with(user(principal("ANALYST")))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"DISABLED\"}"))
                .andExpect(status().isForbidden());
        verify(userAdmin, never()).setStatus(anyString(), anyString(), anyString(), anyString());
    }

    private static BidProject project(String projectId, String bidderRole, String name) {
        return new BidProject(projectId, "tenant_001", name, projectId.toUpperCase(), "招标人",
                bidderRole, LocalDateTime.of(2026, 12, 31, 10, 0), "BIDDING", null,
                LocalDateTime.of(2026, 12, 1, 9, 0));
    }

    private static PilotUserPrincipal principal(String role) {
        return new PilotUserPrincipal("usr_" + role.toLowerCase(), "tester", "hash", "测试用户",
                "tenant_001", "project_001", role, true, (Instant) null);
    }
}
