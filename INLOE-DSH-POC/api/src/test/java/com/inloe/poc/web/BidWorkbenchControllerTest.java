package com.inloe.poc.web;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inloe.poc.auth.LogoutAuditHandler;
import com.inloe.poc.auth.PilotAuthProperties;
import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.auth.SecurityConfig;
import com.inloe.poc.bid.BidClauseService;
import com.inloe.poc.bid.BidDocumentRepository;
import com.inloe.poc.bid.BidExportService;
import com.inloe.poc.bid.BidParseService;
import com.inloe.poc.bid.BidProject;
import com.inloe.poc.bid.BidProjectRepository;
import com.inloe.poc.bid.BidProjectSummary;
import com.inloe.poc.bid.BidReviewService;
import com.inloe.poc.persistence.TaskPersistence;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = BidWorkbenchController.class)
@Import(SecurityConfig.class)
@EnableConfigurationProperties(PilotAuthProperties.class)
class BidWorkbenchControllerTest {

    @Autowired
    private MockMvc mvc;

    @MockBean
    private LogoutAuditHandler logoutAuditHandler;

    @MockBean
    private BidDocumentRepository documents;

    @MockBean
    private BidParseService parseService;

    @MockBean
    private BidClauseService clauses;

    @MockBean
    private BidReviewService reviews;

    @MockBean
    private BidExportService exports;

    @MockBean
    private BidProjectRepository projects;

    @MockBean
    private TaskPersistence persistence;

    @Test
    void overviewShowsBidTabsAndNoInlineScript() throws Exception {
        when(documents.list(eq("tenant_001"), eq("project_001"), any(), any(), anyInt())).thenReturn(List.of());
        when(documents.count("tenant_001", "project_001")).thenReturn(0L);
        when(clauses.indexMatrix("tenant_001", "project_001", true))
                .thenReturn(Map.of("themes", List.of(), "categories", List.of(), "grandTotal", 0));
        when(reviews.listFindings(eq("tenant_001"), eq("project_001"), any(), any(), any(), any(), any(),
                any(), any(), anyInt()))
                .thenReturn(Map.of("findings", List.of(), "summary", Map.of("total", 0, "pendingReview", 0)));
        when(exports.listArtifacts(eq("tenant_001"), eq("project_001"), any(), anyInt()))
                .thenReturn(Map.of("artifacts", List.of()));
        when(projects.findName("tenant_001", "project_001")).thenReturn(Optional.of("金隅试点项目"));

        mvc.perform(get("/workbench/bid").with(user(principal("SUBMITTER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("招采工作台")))
                .andExpect(content().string(containsString("项目文件")))
                .andExpect(content().string(containsString("双维矩阵")))
                .andExpect(content().string(containsString("name=\"_csrf\"")))
                .andExpect(content().string(not(containsString("<script"))));
    }

    @Test
    void adminSeesProjectSwitcher() throws Exception {
        when(documents.list(eq("tenant_001"), eq("project_001"), any(), any(), anyInt())).thenReturn(List.of());
        when(documents.count("tenant_001", "project_001")).thenReturn(0L);
        when(clauses.indexMatrix("tenant_001", "project_001", true))
                .thenReturn(Map.of("themes", List.of(), "categories", List.of(), "grandTotal", 0));
        when(reviews.listFindings(eq("tenant_001"), eq("project_001"), any(), any(), any(), any(), any(),
                any(), any(), anyInt()))
                .thenReturn(Map.of("findings", List.of(), "summary", Map.of("total", 0, "pendingReview", 0)));
        when(exports.listArtifacts(eq("tenant_001"), eq("project_001"), any(), anyInt()))
                .thenReturn(Map.of("artifacts", List.of()));
        when(projects.findName("tenant_001", "project_001")).thenReturn(Optional.of("金隅试点项目"));
        when(projects.listSummaries("tenant_001", 50)).thenReturn(List.of(
                new BidProjectSummary(new BidProject("project_001", "tenant_001", "金隅试点项目",
                        "BBMG-001", "金隅集团", "BIDDER", null, "tender", null,
                        java.time.LocalDateTime.of(2026, 12, 7, 9, 0)), 2, 3, 1)));

        mvc.perform(get("/workbench/bid").with(user(principal("ADMIN", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("项目列表")))
                .andExpect(content().string(containsString("金隅试点项目")))
                .andExpect(content().string(containsString("BBMG-001")));
    }

    @Test
    void approverCannotUseAnotherProject() throws Exception {
        mvc.perform(get("/workbench/bid").param("projectId", "project_002")
                        .with(user(principal("APPROVER", "project_001"))))
                .andExpect(status().isForbidden())
                .andExpect(content().string(containsString("无权访问其他项目")));
    }

    @Test
    void approverCannotRegisterDocument() throws Exception {
        mvc.perform(post("/workbench/bid/documents/doc_1/register")
                        .param("kind", "tender")
                        .with(user(principal("APPROVER", "project_001")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/workbench/bid/documents"));

        verify(parseService, never()).register(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void approverCanRecordFindingReviewWithAudit() throws Exception {
        mvc.perform(post("/workbench/bid/findings/f_1/review")
                        .param("status", "confirmed")
                        .param("note", "证据充分")
                        .with(user(principal("APPROVER", "project_001")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/workbench/bid/findings"));

        verify(reviews).reviewFinding("tenant_001", "f_1", "confirmed", "user_001", "证据充分");
        verify(persistence).recordAudit(eq("tenant_001"), eq("user_001"), eq("HUMAN"),
                eq("BID_FINDING_REVIEW"), eq("f_1"), any());
    }

    private static PilotUserPrincipal principal(String role, String projectId) {
        return new PilotUserPrincipal("user_001", role.toLowerCase() + "_user", "hash",
                "测试" + role, "tenant_001", projectId, role, true, null);
    }
}
