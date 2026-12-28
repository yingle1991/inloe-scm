package com.inloe.poc.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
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
import com.inloe.poc.bid.BidProject;
import com.inloe.poc.bid.BidProjectRepository;
import com.inloe.poc.bid.BidProjectSummary;
import com.inloe.poc.org.OrgScope;
import com.inloe.poc.org.OrgScopeService;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = ProjectController.class)
@Import({SecurityConfig.class, GatewayExceptionHandler.class})
@EnableConfigurationProperties(PilotAuthProperties.class)
class ProjectControllerTest {

    @Autowired
    private MockMvc mvc;

    @MockBean
    private LogoutAuditHandler logoutAuditHandler;

    @MockBean
    private BidProjectRepository projects;

    @MockBean
    private OrgScopeService orgScope;

    @Test
    void adminListsAllProjectsFromTenant() throws Exception {
        when(orgScope.scopeFor(any())).thenReturn(OrgScope.allOf("tenant_001"));
        when(projects.listSummaries(eq("tenant_001"), isNull(), eq(200))).thenReturn(List.of(
                summary("project_001", "城市更新招标", "ZB-2026-001"),
                summary("project_002", "设备采购项目", "ZB-2026-002")));

        mvc.perform(get("/api/projects").with(user(principal("ADMIN", null))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].projectId").value("project_001"))
                .andExpect(jsonPath("$.items[0].name").value("城市更新招标"))
                .andExpect(jsonPath("$.items[0].documentCount").value(2));

        verify(projects).listSummaries("tenant_001", null, 200);
    }

    @Test
    void keywordFiltersByProjectFields() throws Exception {
        when(orgScope.scopeFor(any())).thenReturn(OrgScope.allOf("tenant_001"));
        when(projects.listSummaries(eq("tenant_001"), isNull(), eq(200))).thenReturn(List.of(
                summary("project_001", "城市更新招标", "ZB-2026-001"),
                summary("project_002", "设备采购项目", "ZB-2026-002")));

        mvc.perform(get("/api/projects").param("keyword", "设备").with(user(principal("ADMIN", null))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].projectId").value("project_002"));
    }

    @Test
    void nonAdminIsScopedToAuthorizedOrganizations() throws Exception {
        when(orgScope.scopeFor(any())).thenReturn(new OrgScope("tenant_001", false, Set.of("org_001")));
        when(projects.listSummaries(eq("tenant_001"), eq(Set.of("org_001")), eq(200)))
                .thenReturn(List.of(summary("project_001", "城市更新招标", "ZB-2026-001")));

        mvc.perform(get("/api/projects").with(user(principal("SUBMITTER", "org_001"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1));

        verify(projects).listSummaries("tenant_001", Set.of("org_001"), 200);
    }

    @Test
    void requiresAuthentication() throws Exception {
        mvc.perform(get("/api/projects")).andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsOverlongKeyword() throws Exception {
        mvc.perform(get("/api/projects").param("keyword", "x".repeat(65))
                        .with(user(principal("ADMIN", null))))
                .andExpect(status().isBadRequest());
    }

    private static BidProjectSummary summary(String projectId, String name, String code) {
        BidProject project = new BidProject(projectId, "tenant_001", name, code, "某单位", "bidder",
                LocalDateTime.of(2026, 12, 31, 10, 0), "bidding", null,
                LocalDateTime.of(2026, 12, 1, 10, 0), "org_001");
        return new BidProjectSummary(project, 2, 12, 4);
    }

    private static PilotUserPrincipal principal(String role, String orgId) {
        return new PilotUserPrincipal("usr_test", "tester", "hash", "测试用户",
                "tenant_001", "project_001", role, true, (Instant) null, orgId);
    }
}
