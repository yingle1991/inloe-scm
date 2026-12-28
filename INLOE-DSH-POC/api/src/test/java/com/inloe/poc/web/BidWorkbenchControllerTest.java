package com.inloe.poc.web;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrlPattern;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inloe.poc.auth.LogoutAuditHandler;
import com.inloe.poc.auth.PilotAuthProperties;
import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.auth.SecurityConfig;
import com.inloe.poc.bid.BidClauseService;
import com.inloe.poc.bid.BidCollusionService;
import com.inloe.poc.bid.BidDocumentView;
import com.inloe.poc.bid.BidDocumentRepository;
import com.inloe.poc.bid.BidExportService;
import com.inloe.poc.bid.BidParseService;
import com.inloe.poc.bid.BidPrecheckService;
import com.inloe.poc.bid.BidProject;
import com.inloe.poc.bid.BidProjectRepository;
import com.inloe.poc.bid.BidProjectSummary;
import com.inloe.poc.bid.BidReviewService;
import com.inloe.poc.bid.BidTenderCheckService;
import com.inloe.poc.bid.BidUploadService;
import com.inloe.poc.bid.flow.BidEvalFlowDtos.ConfirmRubricRequest;
import com.inloe.poc.bid.flow.BidEvalFlowDtos.CreateFlowRequest;
import com.inloe.poc.bid.flow.BidEvalFlowException;
import com.inloe.poc.bid.flow.BidEvalFlowService;
import com.inloe.poc.bid.writing.BidWritingService;
import com.inloe.poc.org.OrgScope;
import com.inloe.poc.persistence.TaskPersistence;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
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
    private com.inloe.poc.bid.BidDocumentTaskRepository documentTasks;

    @MockBean
    private BidParseService parseService;

    @MockBean
    private BidUploadService uploads;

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

    @MockBean
    private com.inloe.poc.org.OrgScopeService orgScopeService;

    @MockBean
    private BidEvalFlowService flows;

    @MockBean
    private BidPrecheckService precheck;

    @MockBean
    private BidWritingService writing;

    @MockBean
    private BidTenderCheckService tenderCheck;

    @MockBean
    private BidCollusionService collusion;

    @BeforeEach
    void stubOrgScopeAndProjects() {
        when(orgScopeService.scopeFor(any())).thenAnswer(invocation -> {
            PilotUserPrincipal user = invocation.getArgument(0);
            return OrgScope.allOf(user.tenantId());
        });
        when(orgScopeService.canSeeData(any(), any())).thenReturn(true);
        when(projects.find(any(), any())).thenAnswer(invocation ->
                Optional.of(project((String) invocation.getArgument(1))));
    }

    private static BidProject project(String projectId) {
        return new BidProject(projectId, "tenant_001", "金隅试点项目", "BBMG-001", "金隅集团",
                "BIDDER", null, "tender", null, java.time.LocalDateTime.of(2026, 12, 7, 9, 0), "org_1");
    }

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
                .andExpect(content().string(containsString("招标工作台")))
                .andExpect(content().string(containsString("项目文件")))
                .andExpect(content().string(containsString("条款分布")))
                .andExpect(content().string(containsString("事前审核")))
                .andExpect(content().string(containsString("name=\"_csrf\"")))
                .andExpect(content().string(not(containsString("新建项目"))))
                .andExpect(content().string(not(containsString("/workbench/bid/projects/create"))))
                .andExpect(content().string(not(containsString("<script>"))));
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
        when(projects.listSummaries(eq("tenant_001"), isNull(), eq(50))).thenReturn(List.of(
                new BidProjectSummary(new BidProject("project_001", "tenant_001", "金隅试点项目",
                        "BBMG-001", "金隅集团", "BIDDER", null, "tender", null,
                        java.time.LocalDateTime.of(2026, 12, 7, 9, 0)), 2, 3, 1)));

        mvc.perform(get("/workbench/bid").with(user(principal("ADMIN", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("项目列表")))
                .andExpect(content().string(containsString("金隅试点项目")))
                .andExpect(content().string(containsString("BBMG-001")))
                .andExpect(content().string(containsString("新建项目")))
                .andExpect(content().string(containsString("action=\"/workbench/bid/projects/create\"")));
    }

    @Test
    void adminSeesCreateFormWhenNoProjectsVisible() throws Exception {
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
        when(projects.listSummaries(eq("tenant_001"), isNull(), eq(50))).thenReturn(List.of());

        mvc.perform(get("/workbench/bid").with(user(principal("ADMIN", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("新建项目")))
                .andExpect(content().string(containsString("暂无项目")));
    }

    @Test
    void adminOverviewSidebarAndLinksFollowSelectedProject() throws Exception {
        when(projects.findName("tenant_001", "project_002")).thenReturn(Optional.of("其他项目"));
        when(documents.list(eq("tenant_001"), eq("project_002"), any(), any(), anyInt())).thenReturn(List.of());
        when(documents.count("tenant_001", "project_002")).thenReturn(0L);
        when(clauses.indexMatrix("tenant_001", "project_002", true))
                .thenReturn(Map.of("themes", List.of(), "categories", List.of(), "grandTotal", 0));
        when(reviews.listFindings(eq("tenant_001"), eq("project_002"), any(), any(), any(), any(), any(),
                any(), any(), anyInt()))
                .thenReturn(Map.of("findings", List.of(), "summary", Map.of("total", 0, "pendingReview", 0)));
        when(exports.listArtifacts(eq("tenant_001"), eq("project_002"), any(), anyInt()))
                .thenReturn(Map.of("artifacts", List.of()));
        when(projects.listSummaries(eq("tenant_001"), isNull(), eq(50))).thenReturn(List.of());

        mvc.perform(get("/workbench/bid").param("projectId", "project_002")
                        .with(user(principal("ADMIN", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("其他项目（project_002）")))
                .andExpect(content().string(containsString("href=\"/workbench/tasks?projectId=project_002\"")))
                .andExpect(content().string(containsString("href=\"/workbench/tasks?projectId=project_002#submit\"")))
                .andExpect(content().string(containsString("href=\"/workbench/bid?projectId=project_002\"")));
    }

    @Test
    void adminCanCreateProjectAndRedirectsToIt() throws Exception {
        when(orgScopeService.primaryOrgId(any())).thenReturn("org_1");
        when(projects.create("tenant_001", "org_1", "新项目", "NEW-001", "采购人", "evaluating", "备注"))
                .thenReturn(new BidProject("prj_new", "tenant_001", "新项目", "NEW-001", "采购人",
                        "BIDDER", null, "evaluating", "备注", java.time.LocalDateTime.of(2026, 12, 22, 10, 0),
                        "org_1"));

        mvc.perform(post("/workbench/bid/projects/create")
                        .param("projectId", "project_001")
                        .param("name", " 新项目 ")
                        .param("code", "NEW-001")
                        .param("buyer", "采购人")
                        .param("stage", "evaluating")
                        .param("note", "备注")
                        .with(user(principal("ADMIN", "project_001")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/workbench/bid?projectId=prj_new"))
                .andExpect(flash().attribute("notice", containsString("新项目")));

        verify(projects).create("tenant_001", "org_1", "新项目", "NEW-001", "采购人", "evaluating", "备注");
        verify(persistence).recordAudit(eq("tenant_001"), eq("user_001"), eq("HUMAN"),
                eq("BID_PROJECT_CREATE"), eq("prj_new"), any());
    }

    @Test
    void nonAdminCannotCreateProject() throws Exception {
        mvc.perform(post("/workbench/bid/projects/create")
                        .param("projectId", "project_001")
                        .param("name", "越权项目")
                        .with(user(principal("SUBMITTER", "project_001")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/workbench/bid"))
                .andExpect(flash().attribute("error", containsString("无权执行该操作")));

        verify(projects, never()).create(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void createProjectValidatesNameAndStage() throws Exception {
        mvc.perform(post("/workbench/bid/projects/create")
                        .param("projectId", "project_001")
                        .param("name", "   ")
                        .with(user(principal("ADMIN", "project_001")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/workbench/bid?projectId=project_001"))
                .andExpect(flash().attribute("error", containsString("项目名称不能为空")));

        mvc.perform(post("/workbench/bid/projects/create")
                        .param("projectId", "project_001")
                        .param("name", "新项目")
                        .param("stage", "bogus")
                        .with(user(principal("ADMIN", "project_001")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/workbench/bid?projectId=project_001"))
                .andExpect(flash().attribute("error", containsString("项目阶段须为")));

        verify(projects, never()).create(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void approverCannotUseAnotherProject() throws Exception {
        when(projects.find("tenant_001", "project_002")).thenReturn(Optional.of(new BidProject(
                "project_002", "tenant_001", "其他项目", "BBMG-002", "金隅集团",
                "BIDDER", null, "tender", null, java.time.LocalDateTime.of(2026, 12, 7, 9, 0),
                "org_other")));
        when(orgScopeService.canSeeData(any(), eq("org_other"))).thenReturn(false);

        mvc.perform(get("/workbench/bid").param("projectId", "project_002")
                        .with(user(principal("APPROVER", "project_001"))))
                .andExpect(status().isForbidden())
                .andExpect(content().string(containsString("无权访问其他组织的项目")));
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
    void submitterSeesUploadFormButApproverDoesNot() throws Exception {
        when(documents.list(eq("tenant_001"), eq("project_001"), any(), any(), anyInt())).thenReturn(List.of());

        mvc.perform(get("/workbench/bid/documents").with(user(principal("SUBMITTER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("上传项目文件")))
                .andExpect(content().string(containsString("action=\"/workbench/bid/documents/upload\"")))
                .andExpect(content().string(not(containsString("documents/upload?projectId"))));

        mvc.perform(get("/workbench/bid/documents").with(user(principal("APPROVER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString("上传项目文件"))));
    }

    @Test
    void submitterCanUploadBidDocumentAndAudit() throws Exception {
        when(uploads.maxBytes()).thenReturn(20L * 1024 * 1024);
        when(uploads.upload(eq("tenant_001"), eq("project_001"), eq("user_001"), any(), eq("投标文件.docx"),
                eq("bid"), eq("河北金隅机械制造有限公司"), eq("V1.0")))
                .thenReturn(Map.of("documentId", "doc_up_1", "filename", "投标文件.docx",
                        "blockCount", 42, "pageCount", 3));
        MockMultipartFile file = new MockMultipartFile("file", "投标文件.docx",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                "docx-bytes".getBytes());

        mvc.perform(multipart("/workbench/bid/documents/upload").file(file)
                        .param("kind", "bid")
                        .param("subject", "河北金隅机械制造有限公司")
                        .param("version", "V1.0")
                        .with(user(principal("SUBMITTER", "project_001")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/workbench/bid/documents"));

        verify(persistence).recordAudit(eq("tenant_001"), eq("user_001"), eq("HUMAN"),
                eq("BID_DOCUMENT_UPLOAD"), eq("doc_up_1"), any());
    }

    @Test
    void approverCannotUploadDocument() throws Exception {
        MockMultipartFile file = new MockMultipartFile("file", "投标文件.docx",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                "docx-bytes".getBytes());

        mvc.perform(multipart("/workbench/bid/documents/upload").file(file)
                        .param("kind", "bid")
                        .param("subject", "河北金隅机械制造有限公司")
                        .with(user(principal("APPROVER", "project_001")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/workbench/bid/documents"));

        verify(uploads, never()).upload(any(), any(), any(), any(), any(), any(), any(), any());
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

    @Test
    void submitterCanRunResponseCheckAndAudit() throws Exception {
        when(reviews.responseCheck("tenant_001", "project_001", "河北金隅机械制造有限公司", null, true, 1000))
                .thenReturn(Map.of("clausesChecked", 113, "scored", 112, "byVerdict",
                        List.of(Map.of("verdict", "supported", "label", "文件证据支持满足", "count", 21))));

        mvc.perform(post("/workbench/bid/findings/check")
                        .param("subject", "河北金隅机械制造有限公司")
                        .param("keepReviewed", "1")
                        .with(user(principal("SUBMITTER", "project_001")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/workbench/bid/findings"));

        verify(persistence).recordAudit(eq("tenant_001"), eq("user_001"), eq("HUMAN"),
                eq("BID_RESPONSE_CHECK"), eq("河北金隅机械制造有限公司"), any());
    }

    @Test
    void approverCannotRunResponseCheck() throws Exception {
        mvc.perform(post("/workbench/bid/findings/check")
                        .param("subject", "河北金隅机械制造有限公司")
                        .with(user(principal("APPROVER", "project_001")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/workbench/bid/findings"));

        verify(reviews, never()).responseCheck(any(), any(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean(),
                anyInt());
    }

    @Test
    void findingsPageListsBidderAndCheckForm() throws Exception {
        when(reviews.listFindings(eq("tenant_001"), eq("project_001"), any(), any(), any(), any(), any(),
                any(), any(), anyInt()))
                .thenReturn(Map.of("findings", List.of(), "summary", Map.of("total", 0, "pendingReview", 0)));
        when(reviews.bidderList("tenant_001", "project_001")).thenReturn(Map.of("bidders",
                List.of(Map.of("subject", "河北金隅机械制造有限公司", "docCount", 1))));
        when(documents.list(eq("tenant_001"), eq("project_001"), any(), any(), anyInt())).thenReturn(List.of());

        mvc.perform(get("/workbench/bid/findings").with(user(principal("SUBMITTER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("运行对照评判")))
                .andExpect(content().string(containsString("河北金隅机械制造有限公司（1 册）")));
    }

    @Test
    void submitterCanRunScoringAndAudit() throws Exception {
        when(reviews.scoreSheet("tenant_001", "project_001", "河北金隅机械制造有限公司", 1000))
                .thenReturn(scoreSheetFixture());

        mvc.perform(post("/workbench/bid/scoring/run")
                        .param("subject", "河北金隅机械制造有限公司")
                        .with(user(principal("SUBMITTER", "project_001")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrlPattern("/workbench/bid/scoring?subject=*"));

        verify(persistence).recordAudit(eq("tenant_001"), eq("user_001"), eq("HUMAN"),
                eq("BID_SCORE_SHEET"), eq("河北金隅机械制造有限公司"), any());
    }

    @Test
    void approverCannotRunScoring() throws Exception {
        mvc.perform(post("/workbench/bid/scoring/run")
                        .param("subject", "河北金隅机械制造有限公司")
                        .with(user(principal("APPROVER", "project_001")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrlPattern("/workbench/bid/scoring?subject=*"));

        verify(reviews, never()).scoreSheet(any(), any(), any(), anyInt());
    }

    @Test
    void scoringPageShowsFormForSubmitterAndResultForSubject() throws Exception {
        when(reviews.bidderList("tenant_001", "project_001")).thenReturn(Map.of("bidders",
                List.of(Map.of("subject", "河北金隅机械制造有限公司", "docCount", 1, "parsed", 1))));
        when(reviews.scoreSheet("tenant_001", "project_001", "河北金隅机械制造有限公司", 1000))
                .thenReturn(scoreSheetFixture());

        mvc.perform(get("/workbench/bid/scoring").param("subject", "河北金隅机械制造有限公司")
                        .with(user(principal("SUBMITTER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("生成评分测算")))
                .andExpect(content().string(containsString("action=\"/workbench/bid/scoring/run\"")))
                .andExpect(content().string(containsString("识别满分合计")))
                .andExpect(content().string(containsString("经营状况")))
                .andExpect(content().string(containsString("按评分规则人工赋分")));
    }

    @Test
    void approverSeesScoringResultsWithoutRunForm() throws Exception {
        when(reviews.bidderList("tenant_001", "project_001")).thenReturn(Map.of("bidders", List.of()));
        when(reviews.scoreSheet("tenant_001", "project_001", "河北金隅机械制造有限公司", 1000))
                .thenReturn(scoreSheetFixture());

        mvc.perform(get("/workbench/bid/scoring").param("subject", "河北金隅机械制造有限公司")
                        .with(user(principal("APPROVER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("评分测算表")))
                .andExpect(content().string(not(containsString("生成评分测算"))));
    }


    @Test
    void workflowPageShowsCreateFormAndAwaitingRubricDetail() throws Exception {
        when(reviews.bidderList("tenant_001", "project_001")).thenReturn(Map.of("bidders",
                List.of(Map.of("subject", "众聘帮（天津）人力资源有限公司", "parsed", 1, "blocks", 285))));
        when(flows.list(any(), eq("project_001"), eq(100))).thenReturn(Map.of("flows", List.of(
                Map.of("flowId", "flw_1", "projectId", "project_001", "name", "标书评标流程 · 金隅试点项目",
                        "status", "AWAITING_RUBRIC", "statusLabel", "待确认评分表",
                        "currentStage", "tender", "stageLabel", "招标文件解析"))));
        when(flows.get(any(), eq("flw_1"))).thenReturn(workflowDetailFixture("AWAITING_RUBRIC"));

        mvc.perform(get("/workbench/bid/workflow").with(user(principal("SUBMITTER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("评标流程")))
                .andExpect(content().string(containsString("action=\"/workbench/bid/workflow\"")))
                .andExpect(content().string(containsString("众聘帮（天津）人力资源有限公司")))
                .andExpect(content().string(containsString("data-flow-id=\"flw_1\"")))
                .andExpect(content().string(containsString("data-flow-status=\"AWAITING_RUBRIC\"")))
                .andExpect(content().string(containsString("确认评分表并继续执行")))
                .andExpect(content().string(containsString("action=\"/workbench/bid/workflow/flw_1/rubric\"")))
                .andExpect(content().string(containsString("<script src=\"/workbench-flow.js\" defer></script>")))
                .andExpect(content().string(not(containsString("<script>"))));
    }

    @Test
    void workflowPageHidesCreateFormForApprover() throws Exception {
        when(reviews.bidderList("tenant_001", "project_001")).thenReturn(Map.of("bidders", List.of()));
        when(flows.list(any(), eq("project_001"), eq(100))).thenReturn(Map.of("flows", List.of()));

        mvc.perform(get("/workbench/bid/workflow").with(user(principal("APPROVER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("评标流程")))
                .andExpect(content().string(not(containsString("action=\"/workbench/bid/workflow\""))));
    }

    @Test
    void submitterCanCreateWorkflow() throws Exception {
        when(flows.create(any(), any(CreateFlowRequest.class))).thenReturn(Map.of("flowId", "flw_new"));

        mvc.perform(post("/workbench/bid/workflow")
                        .param("name", "测试评标流程")
                        .param("subject", "众聘帮（天津）人力资源有限公司")
                        .param("maxItems", "6")
                        .with(user(principal("SUBMITTER", "project_001")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/workbench/bid/workflow?flowId=flw_new"));

        verify(flows).create(any(), eq(new CreateFlowRequest("project_001", "测试评标流程",
                List.of("众聘帮（天津）人力资源有限公司"), 6)));
    }

    @Test
    void createWorkflowValidationErrorRedirectsWithFlash() throws Exception {
        when(flows.create(any(), any(CreateFlowRequest.class)))
                .thenThrow(BidEvalFlowException.badRequest("FLOW_NO_BIDDERS", "投标人缺少已解析投标文件"));

        mvc.perform(post("/workbench/bid/workflow")
                        .param("subject", "不存在的投标人")
                        .with(user(principal("SUBMITTER", "project_001")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/workbench/bid/workflow"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash()
                        .attribute("error", "投标人缺少已解析投标文件"));
    }

    @Test
    void approverCannotCreateWorkflow() throws Exception {
        mvc.perform(post("/workbench/bid/workflow")
                        .param("subject", "众聘帮（天津）人力资源有限公司")
                        .with(user(principal("APPROVER", "project_001")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/workbench/bid/workflow"));

        verify(flows, never()).create(any(), any());
    }

    @Test
    void submitterCanConfirmRubricAndCancelWorkflow() throws Exception {
        mvc.perform(post("/workbench/bid/workflow/flw_1/rubric")
                        .param("itemId", "R01", "")
                        .param("itemName", "技术方案", "")
                        .param("itemCriteria", "方案完整可行", "")
                        .param("itemMaxScore", "15", "")
                        .param("itemKind", "scoring", "")
                        .param("gateClauseId", "G01", "")
                        .param("gateText", "须具备独立法人资格", "")
                        .param("gateCategory", "qualification", "")
                        .with(user(principal("SUBMITTER", "project_001")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/workbench/bid/workflow?flowId=flw_1"));

        org.mockito.ArgumentCaptor<ConfirmRubricRequest> captor =
                org.mockito.ArgumentCaptor.forClass(ConfirmRubricRequest.class);
        verify(flows).confirmRubric(any(), eq("flw_1"), captor.capture());
        org.junit.jupiter.api.Assertions.assertEquals(1, captor.getValue().items().size());
        org.junit.jupiter.api.Assertions.assertEquals("R01", captor.getValue().items().get(0).itemId());
        org.junit.jupiter.api.Assertions.assertEquals(15.0, captor.getValue().items().get(0).maxScore());
        org.junit.jupiter.api.Assertions.assertEquals(1, captor.getValue().gateClauses().size());
        org.junit.jupiter.api.Assertions.assertEquals("G01", captor.getValue().gateClauses().get(0).clauseId());

        mvc.perform(post("/workbench/bid/workflow/flw_1/cancel")
                        .with(user(principal("SUBMITTER", "project_001")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/workbench/bid/workflow?flowId=flw_1"));

        verify(flows).cancel(any(), eq("flw_1"));
    }

    @Test
    void adminWorkflowPageShowsTemplateSelectAndAdminLinkWithoutCanvas() throws Exception {
        when(reviews.bidderList("tenant_001", "project_001")).thenReturn(Map.of("bidders", List.of()));
        when(flows.list(any(), eq("project_001"), eq(100))).thenReturn(Map.of("flows", List.of()));
        when(flows.listTemplates(any())).thenReturn(Map.of("templates", List.of(
                Map.of("templateId", "default", "name", "BBMG 标准五阶段（默认）", "builtIn", true),
                Map.of("templateId", "tpl_custom1", "name", "精简模板", "builtIn", false)), "total", 2));

        mvc.perform(get("/workbench/bid/workflow")
                        .with(user(principal("ADMIN", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("id=\"wf-template\"")))
                .andExpect(content().string(containsString("value=\"tpl_custom1\"")))
                .andExpect(content().string(containsString("精简模板")))
                .andExpect(content().string(containsString("由管理端维护")))
                .andExpect(content().string(containsString("href=\"/workbench/settings/flow-templates\"")))
                .andExpect(content().string(not(containsString("id=\"flow-template-canvas\""))))
                .andExpect(content().string(not(containsString("action=\"/workbench/bid/workflow/template\""))))
                .andExpect(content().string(not(containsString("保存为自定义模板"))))
                .andExpect(content().string(not(containsString("enabled_bbmg-bid-evidence-verify"))))
                .andExpect(content().string(not(containsString("<script>"))));
        verify(flows, never()).getTemplate(any(), any());
    }

    @Test
    void submitterWorkflowPageShowsTemplateSelectWithoutAdminLink() throws Exception {
        when(reviews.bidderList("tenant_001", "project_001")).thenReturn(Map.of("bidders", List.of()));
        when(flows.list(any(), eq("project_001"), eq(100))).thenReturn(Map.of("flows", List.of()));
        when(flows.listTemplates(any())).thenReturn(Map.of("templates", List.of(
                Map.of("templateId", "default", "name", "BBMG 标准五阶段（默认）", "builtIn", true)), "total", 1));

        mvc.perform(get("/workbench/bid/workflow")
                        .with(user(principal("SUBMITTER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("id=\"wf-template\"")))
                .andExpect(content().string(containsString("由管理端维护")))
                .andExpect(content().string(containsString("如需调整请联系管理员")))
                .andExpect(content().string(not(containsString("href=\"/workbench/settings/flow-templates\""))))
                .andExpect(content().string(not(containsString("id=\"flow-template-canvas\""))))
                .andExpect(content().string(not(containsString("保存为自定义模板"))));
    }

    @Test
    void submitterCanCreateWorkflowWithTemplate() throws Exception {
        when(flows.create(any(), any(CreateFlowRequest.class))).thenReturn(Map.of("flowId", "flw_tpl"));

        mvc.perform(post("/workbench/bid/workflow")
                        .param("name", "模板流程")
                        .param("templateId", "tpl_custom1")
                        .with(user(principal("SUBMITTER", "project_001")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/workbench/bid/workflow?flowId=flw_tpl"));

        verify(flows).create(any(), eq(new CreateFlowRequest("project_001", "模板流程", null, null, "tpl_custom1")));
    }

    private static Map<String, Object> workflowDetailFixture(String status) {
        return Map.ofEntries(
                Map.entry("flowId", "flw_1"),
                Map.entry("projectId", "project_001"),
                Map.entry("name", "标书评标流程 · 金隅试点项目"),
                Map.entry("status", status),
                Map.entry("statusLabel", "待确认评分表"),
                Map.entry("currentStage", "tender"),
                Map.entry("stageLabel", "招标文件解析"),
                Map.entry("rubricStatus", "draft"),
                Map.entry("createdBy", "user_001"),
                Map.entry("createdByName", "测试SUBMITTER"),
                Map.entry("createdAt", "2026-12-19T10:00:00"),
                Map.entry("errorCode", ""),
                Map.entry("errorMessage", ""),
                Map.entry("stages", List.of(Map.of("key", "extract", "label", "文档解析",
                        "status", "completed", "statusLabel", "已完成", "summary", "1 份文件",
                        "employees", List.of(Map.of("agentProfile", "bbmg-bid-page-ocr", "label", "OCR 数字员工"))))),
                Map.entry("rubric", Map.of("source", "draft", "confirmed", false,
                        "totalMaxScore", 15.0,
                        "items", List.of(Map.of("itemId", "R01", "name", "技术方案", "criteria", "方案完整可行",
                                "maxScore", 15.0, "kind", "scoring", "source", "draft")),
                        "gateClauses", List.of(Map.of("clauseId", "G01", "text", "须具备独立法人资格",
                                "category", "qualification", "source", "draft")))),
                Map.entry("requirements", List.of()),
                Map.entry("documents", List.of()),
                Map.entry("scoring", Map.of()),
                Map.entry("report", Map.of()),
                Map.entry("events", List.of()));
    }

    private static Map<String, Object> scoreSheetFixture() {
        return Map.of(
                "subject", "河北金隅机械制造有限公司",
                "items", List.of(Map.ofEntries(
                        Map.entry("clauseId", "clc_1"), Map.entry("code", "2.2.1"),
                        Map.entry("title", "经营状况"),
                        Map.entry("locator", "招标文件 § 第三章 评标办法"), Map.entry("maxScore", 5.0),
                        Map.entry("ranking", false),
                        Map.entry("verdict", "supported"), Map.entry("verdictLabel", "文件证据支持满足"),
                        Map.entry("evidence", "检出响应表述（投标文件 § 三、商务响应）"),
                        Map.entry("limitation", "文本层见承诺／索引，未核验附件。"),
                        Map.entry("suggestion", "有响应线索（0–5 分）：按评分规则人工赋分"))),
                "summary", Map.of("items", 1, "withMaxScore", 1, "totalMaxScore", "5",
                        "evidenceHits", 1, "rankingItems", 0, "noEvidence", 0),
                "method", "评分项满分识别 × 投标人成套文本层证据定位（辅助表，不自动赋分）",
                "hint", "本表只识别满分并定位文本层证据，不自动赋分。");
    }

    @Test
    void supplierOverviewShowsOnlyDocumentPrepAndPrecheckTabs() throws Exception {
        when(projects.find("tenant_001", "project_001")).thenReturn(Optional.of(new BidProject(
                "project_001", "tenant_001", "供应商投标项目", "BBMG-SUP", "金隅集团", "BIDDER",
                null, "tender", null, java.time.LocalDateTime.of(2026, 12, 19, 9, 0),
                "org_supplier")));
        when(documents.list(eq("tenant_001"), eq("project_001"), any(), any(), anyInt())).thenReturn(List.of());
        when(documents.count("tenant_001", "project_001")).thenReturn(0L);
        when(clauses.indexMatrix("tenant_001", "project_001", true))
                .thenReturn(Map.of("themes", List.of(), "categories", List.of(), "grandTotal", 0));
        when(reviews.listFindings(eq("tenant_001"), eq("project_001"), any(), any(), any(), any(), any(),
                any(), any(), anyInt()))
                .thenReturn(Map.of("findings", List.of(), "summary", Map.of("total", 0, "pendingReview", 0)));
        when(exports.listArtifacts(eq("tenant_001"), eq("project_001"), any(), anyInt()))
                .thenReturn(Map.of("artifacts", List.of()));
        when(projects.findName("tenant_001", "project_001")).thenReturn(Optional.of("供应商投标项目"));

        mvc.perform(get("/workbench/bid").with(user(new PilotUserPrincipal("usr_s", "supplier_user", "hash",
                        "供应商", "tenant_001", "project_001", "SUPPLIER", true, null, "org_supplier"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("投标工作台")))
                .andExpect(content().string(not(containsString("招标工作台"))))
                .andExpect(content().string(containsString("条款分布")))
                .andExpect(content().string(containsString("事前审核")))
                .andExpect(content().string(not(containsString("/workbench/bid/findings"))))
                .andExpect(content().string(not(containsString("/workbench/bid/scoring"))))
                .andExpect(content().string(not(containsString("/workbench/bid/workflow"))))
                .andExpect(content().string(not(containsString("/workbench/bid/artifacts"))));
    }

    @Test
    void supplierCannotOpenEvaluationPages() throws Exception {
        for (String path : List.of("/findings", "/scoring", "/workflow", "/artifacts")) {
            mvc.perform(get("/workbench/bid" + path)
                            .with(user(new PilotUserPrincipal("usr_s", "supplier_user", "hash",
                                    "供应商", "tenant_001", "project_001", "SUPPLIER", true, null, "org_supplier"))))
                    .andExpect(status().isForbidden())
                    .andExpect(content().string(containsString("投标工作台账号仅可访问文档准备与事前审核")));
        }
    }

    @Test
    void precheckPageForSupplierShowsResponseMatrixWithoutReviewForm() throws Exception {
        when(reviews.bidderList("tenant_001", "project_001")).thenReturn(Map.of("bidders", List.of(
                Map.of("subject", "北京示例科技有限公司", "docCount", 2, "parsed", 2, "ready", true))));
        when(precheck.matrix("tenant_001", "project_001", "北京示例科技有限公司", 1000))
                .thenReturn(precheckMatrixWithFinding());

        mvc.perform(get("/workbench/bid/precheck")
                        .param("projectId", "project_001")
                        .param("subject", "北京示例科技有限公司")
                        .with(user(principal("SUPPLIER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("投标文件事前审核")))
                .andExpect(content().string(containsString("投标响应矩阵")))
                .andExpect(content().string(containsString("修改建议")))
                .andExpect(content().string(containsString("审核报告 HTML")))
                .andExpect(content().string(not(containsString("/workbench/bid/precheck/findings/fnd_1/review"))));
    }

    @Test
    void precheckPageForSubmitterShowsReviewForm() throws Exception {
        when(reviews.bidderList("tenant_001", "project_001")).thenReturn(Map.of("bidders", List.of(
                Map.of("subject", "北京示例科技有限公司", "docCount", 2, "parsed", 2, "ready", true))));
        when(precheck.matrix("tenant_001", "project_001", "北京示例科技有限公司", 1000))
                .thenReturn(precheckMatrixWithFinding());

        mvc.perform(get("/workbench/bid/precheck")
                        .param("projectId", "project_001")
                        .param("subject", "北京示例科技有限公司")
                        .with(user(principal("SUBMITTER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("/workbench/bid/precheck/findings/fnd_1/review")));
    }

    @Test
    void precheckPageWithoutBidderShowsPendingClauseBaseline() throws Exception {
        when(reviews.bidderList("tenant_001", "project_001")).thenReturn(Map.of("bidders", List.of()));
        when(precheck.baselineMatrix("tenant_001", "project_001", 1000)).thenReturn(precheckMatrixWithFinding());

        mvc.perform(get("/workbench/bid/precheck")
                        .param("projectId", "project_001")
                        .with(user(principal("SUBMITTER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("投标响应矩阵")))
                .andExpect(content().string(containsString("已识别启用招标条款")))
                .andExpect(content().string(containsString("条款底账")));
        verify(clauses).syncAnalysis("tenant_001", "project_001");
    }

    @Test
    void supplierPrecheckReviewIsRejectedWithoutWrite() throws Exception {
        mvc.perform(post("/workbench/bid/precheck/findings/fnd_1/review")
                        .param("projectId", "project_001")
                        .param("subject", "北京示例科技有限公司")
                        .param("status", "confirmed")
                        .with(user(principal("SUPPLIER", "project_001")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attributeExists("error"));
        verify(reviews, never()).reviewFinding(any(), any(), any(), any(), any());
    }

    @Test
    void supplierCanRunPrecheck() throws Exception {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("clausesChecked", 2);
        result.put("documentIssues", 1);
        result.put("bySeverity", List.of(
                Map.of("severity", "BLOCKER", "label", "废标阻断", "count", 1),
                Map.of("severity", "HIGH", "label", "高风险", "count", 2)));
        when(precheck.run("tenant_001", "project_001", "北京示例科技有限公司", null, true)).thenReturn(result);

        mvc.perform(post("/workbench/bid/precheck/run")
                        .param("projectId", "project_001")
                        .param("subject", "北京示例科技有限公司")
                        .param("keepReviewed", "1")
                        .with(user(principal("SUPPLIER", "project_001")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrlPattern("/workbench/bid/precheck?subject=*"))
                .andExpect(flash().attribute("notice",
                        containsString("废标阻断 1 / 高风险 2 / 一般 0 / 优化 0")));
        verify(precheck).run("tenant_001", "project_001", "北京示例科技有限公司", null, true);
    }

    @Test
    void precheckReportReturnsHtml() throws Exception {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("subject", "北京示例科技有限公司");
        report.put("projectId", "project_001");
        report.put("generatedAt", "2026-12-19T10:00:00Z");
        report.put("method", "A05 + P01");
        report.put("disclaimer", "仅供参考");
        report.put("summary", Map.of("clausesTotal", 2, "checked", 1, "pending", 1, "pendingReview", 1));
        report.put("byVerdict", List.of());
        report.put("bySeverity", List.of());
        report.put("rows", List.of());
        report.put("docIssues", List.of());
        when(precheck.report("tenant_001", "project_001", "北京示例科技有限公司", 1000)).thenReturn(report);

        mvc.perform(get("/workbench/bid/precheck/report")
                        .param("projectId", "project_001")
                        .param("subject", "北京示例科技有限公司")
                        .with(user(principal("SUPPLIER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
                .andExpect(content().string(containsString("投标文件事前审核报告")))
                .andExpect(content().string(containsString("仅供参考")));
    }

    @Test
    void supplierCannotOpenWritingForUnboundOrOtherProject() throws Exception {
        mvc.perform(get("/workbench/bid/writing")
                        .param("projectId", "project_001")
                        .with(user(new PilotUserPrincipal("usr_s", "supplier_user", "hash",
                                "供应商", "tenant_001", null, "SUPPLIER", true, null, "org_supplier"))))
                .andExpect(status().isForbidden())
                .andExpect(content().string(containsString("未绑定投标项目")));
        mvc.perform(get("/workbench/bid/writing")
                        .param("projectId", "project_002")
                        .with(user(principal("SUPPLIER", "project_001"))))
                .andExpect(status().isForbidden())
                .andExpect(content().string(containsString("只能访问绑定的投标项目")));
        verify(writing, never()).view(any(), any(), any());
    }

    @Test
    void writingPageForSupplierShowsPrepareFormAndNoInlineScript() throws Exception {
        when(reviews.bidderList("tenant_001", "project_001"))
                .thenReturn(Map.of("bidders", List.of(bidder("北京示例科技有限公司"))));
        when(writing.view("tenant_001", "project_001", "北京示例科技有限公司"))
                .thenReturn(writingEmptyView());

        mvc.perform(get("/workbench/bid/writing")
                        .param("projectId", "project_001")
                        .param("subject", "北京示例科技有限公司")
                        .with(user(principal("SUPPLIER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("标书撰写")))
                .andExpect(content().string(containsString("初始化标书草稿")))
                .andExpect(content().string(containsString("action=\"/workbench/bid/writing/prepare\"")))
                .andExpect(content().string(containsString("初始化「北京示例科技有限公司」标书草稿")))
                .andExpect(content().string(not(containsString("<script>"))));
    }

    @Test
    void writingChatWithNoSubjectSelectsBidder() throws Exception {
        mvc.perform(post("/workbench/bid/writing/chat")
                        .param("projectId", "project_001")
                        .param("message", "北京示例科技有限公司")
                        .with(user(principal("SUPPLIER", "project_001")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrlPattern("/workbench/bid/writing?subject=*"))
                .andExpect(flash().attribute("chatUser", "北京示例科技有限公司"));
        verify(writing, never()).view(any(), any(), any());
    }

    @Test
    void writingChatInitializesDraftWhenAsked() throws Exception {
        when(writing.view("tenant_001", "project_001", "北京示例科技有限公司"))
                .thenReturn(writingEmptyView());
        when(writing.prepare("tenant_001", "project_001", "北京示例科技有限公司", "user_001", "测试SUPPLIER"))
                .thenReturn(Map.of("created", true, "draftId", "wdr_1", "chapters", 4, "facts", 5,
                        "outlineNotes", "来源：招标文件格式章节"));

        mvc.perform(post("/workbench/bid/writing/chat")
                        .param("projectId", "project_001")
                        .param("subject", "北京示例科技有限公司")
                        .param("message", "开始写标书")
                        .with(user(principal("SUPPLIER", "project_001")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrlPattern("/workbench/bid/writing?subject=*"))
                .andExpect(flash().attribute("chatUser", "开始写标书"))
                .andExpect(flash().attribute("notice", containsString("4 个章节")))
                .andExpect(flash().attribute("notice", containsString("5 项待确认事实")));
        verify(writing).prepare("tenant_001", "project_001", "北京示例科技有限公司", "user_001", "测试SUPPLIER");
        verify(persistence).recordAudit(eq("tenant_001"), eq("user_001"), eq("HUMAN"),
                eq("BID_WRITING_PREPARE"), eq("北京示例科技有限公司"), any());
    }

    @Test
    void writingChatConfirmsAllFactsWhenAsked() throws Exception {
        Map<String, Object> view = writingEmptyView();
        view.put("hasDraft", true);
        Map<String, Object> fact = new LinkedHashMap<>();
        fact.put("factKey", "project_name");
        fact.put("factLabel", "项目名称");
        fact.put("factValue", "金隅试点项目");
        fact.put("status", "pending");
        view.put("facts", List.of(fact));
        when(writing.view("tenant_001", "project_001", "北京示例科技有限公司")).thenReturn(view);
        when(writing.saveFact("tenant_001", "project_001", "北京示例科技有限公司", "project_name",
                "项目名称", "金隅试点项目", "confirmed", "测试SUPPLIER"))
                .thenReturn(Map.of("factKey", "project_name", "factLabel", "项目名称",
                        "factValue", "金隅试点项目", "status", "confirmed"));

        mvc.perform(post("/workbench/bid/writing/chat")
                        .param("projectId", "project_001")
                        .param("subject", "北京示例科技有限公司")
                        .param("message", "确认全部事实")
                        .with(user(principal("SUPPLIER", "project_001")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("notice", containsString("已确认 1 项事实")));
        verify(writing).saveFact("tenant_001", "project_001", "北京示例科技有限公司", "project_name",
                "项目名称", "金隅试点项目", "confirmed", "测试SUPPLIER");
        verify(persistence).recordAudit(eq("tenant_001"), eq("user_001"), eq("HUMAN"),
                eq("BID_WRITING_FACT_CONFIRM_ALL"), eq("北京示例科技有限公司"), any());
    }

    @Test
    void writingChatGeneratesMatchedChapterWithInstruction() throws Exception {
        Map<String, Object> view = writingEmptyView();
        view.put("hasDraft", true);
        view.put("facts", List.of());
        Map<String, Object> chapter = new LinkedHashMap<>();
        chapter.put("chapterId", "wch_1");
        chapter.put("chapterNo", 1);
        chapter.put("title", "技术方案");
        chapter.put("chapterType", "locked_outline");
        chapter.put("content", "");
        view.put("chapters", List.of(chapter));
        when(writing.view("tenant_001", "project_001", "北京示例科技有限公司")).thenReturn(view);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("versionNo", 1);
        result.put("wordCount", 1280);
        result.put("modelSummary", "baidu/qwen38-27b");
        when(writing.generateChapter("tenant_001", "project_001", "北京示例科技有限公司", "wch_1",
                "突出本地服务团队", "测试SUPPLIER")).thenReturn(result);

        mvc.perform(post("/workbench/bid/writing/chat")
                        .param("projectId", "project_001")
                        .param("subject", "北京示例科技有限公司")
                        .param("message", "生成第 1 章，突出本地服务团队")
                        .with(user(principal("SUPPLIER", "project_001")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("notice", containsString("章节已生成：v1（1280 字）")))
                .andExpect(flash().attribute("notice", containsString("baidu/qwen38-27b")));
        verify(writing).generateChapter("tenant_001", "project_001", "北京示例科技有限公司", "wch_1",
                "突出本地服务团队", "测试SUPPLIER");
        verify(persistence).recordAudit(eq("tenant_001"), eq("user_001"), eq("HUMAN"),
                eq("BID_WRITING_CHAPTER_GENERATE"), eq("wch_1"), any());
    }

    @Test
    void writingPrepareForSupplierCallsServiceAndAudit() throws Exception {
        when(writing.prepare("tenant_001", "project_001", "北京示例科技有限公司", "user_001", "测试SUPPLIER"))
                .thenReturn(Map.of("created", true, "draftId", "wdr_1", "chapters", 4, "facts", 5,
                        "outlineNotes", "来源：招标文件格式章节"));
        when(reviews.bidderList("tenant_001", "project_001")).thenReturn(Map.of("bidders", List.of()));

        mvc.perform(post("/workbench/bid/writing/prepare")
                        .param("projectId", "project_001")
                        .param("subject", "北京示例科技有限公司")
                        .with(user(principal("SUPPLIER", "project_001")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrlPattern("/workbench/bid/writing?subject=*"))
                .andExpect(flash().attribute("notice", containsString("4 个章节")))
                .andExpect(flash().attribute("notice", containsString("5 项待确认事实")));
        verify(writing).prepare("tenant_001", "project_001", "北京示例科技有限公司", "user_001", "测试SUPPLIER");
        verify(persistence).recordAudit(eq("tenant_001"), eq("user_001"), eq("HUMAN"),
                eq("BID_WRITING_PREPARE"), eq("北京示例科技有限公司"), any());
    }

    @Test
    void writingPrepareDeniedForApprover() throws Exception {
        mvc.perform(post("/workbench/bid/writing/prepare")
                        .param("projectId", "project_001")
                        .param("subject", "北京示例科技有限公司")
                        .with(user(principal("APPROVER", "project_001")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrlPattern("/workbench/bid/writing*"))
                .andExpect(flash().attribute("error", containsString("无权执行该操作")));
        verify(writing, never()).prepare(any(), any(), any(), any(), any());
    }

    @Test
    void writingIsVisibleOnlyToSupplierAndAdmin() throws Exception {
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
        when(projects.listSummaries(eq("tenant_001"), isNull(), eq(50))).thenReturn(List.of());

        for (String role : List.of("SUBMITTER", "APPROVER", "ANALYST")) {
            mvc.perform(get("/workbench/bid").with(user(principal(role, "project_001"))))
                    .andExpect(status().isOk())
                    .andExpect(content().string(not(containsString("/workbench/bid/writing"))))
                    .andExpect(content().string(not(containsString(">标书撰写</a>"))));
        }
        mvc.perform(get("/workbench/bid").with(user(principal("SUPPLIER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(">标书撰写</a>")))
                .andExpect(content().string(containsString("/workbench/bid/writing")));
        mvc.perform(get("/workbench/bid").with(user(principal("ADMIN", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(">标书撰写</a>")))
                .andExpect(content().string(containsString("/workbench/bid/writing")));
    }

    @Test
    void writingPagesReturn403ForInternalTenderRoles() throws Exception {
        for (String role : List.of("SUBMITTER", "APPROVER", "ANALYST")) {
            PilotUserPrincipal user = principal(role, "project_001");
            mvc.perform(get("/workbench/bid/writing")
                            .param("projectId", "project_001")
                            .param("subject", "北京示例科技有限公司")
                            .with(user(user)))
                    .andExpect(status().isForbidden())
                    .andExpect(content().string(containsString("标书撰写仅对供应商投标工作台开放")));
            mvc.perform(get("/workbench/bid/writing/report")
                            .param("projectId", "project_001")
                            .param("subject", "北京示例科技有限公司")
                            .with(user(user)))
                    .andExpect(status().isForbidden())
                    .andExpect(content().string(containsString("标书撰写仅对供应商投标工作台开放")));
            mvc.perform(get("/workbench/bid/writing/export")
                            .param("projectId", "project_001")
                            .param("subject", "北京示例科技有限公司")
                            .param("format", "docx")
                            .with(user(user)))
                    .andExpect(status().isForbidden())
                    .andExpect(content().string(containsString("标书撰写仅对供应商投标工作台开放")));
        }
        verify(writing, never()).view(any(), any(), any());
        verify(writing, never()).report(any(), any(), any());
        verify(writing, never()).docx(any(), any(), any());
    }

    @Test
    void adminCanReadWritingPageButCannotWrite() throws Exception {
        when(reviews.bidderList("tenant_001", "project_001"))
                .thenReturn(Map.of("bidders", List.of(bidder("北京示例科技有限公司"))));
        Map<String, Object> view = writingEmptyView();
        view.put("hasDraft", true);
        Map<String, Object> fact = new LinkedHashMap<>();
        fact.put("factKey", "project_name");
        fact.put("factLabel", "项目名称");
        fact.put("factValue", "金隅试点项目");
        fact.put("status", "pending");
        fact.put("statusLabel", "待确认");
        fact.put("source", "项目登记");
        view.put("facts", List.of(fact));
        when(writing.view("tenant_001", "project_001", "北京示例科技有限公司")).thenReturn(view);

        mvc.perform(get("/workbench/bid/writing")
                        .param("projectId", "project_001")
                        .param("subject", "北京示例科技有限公司")
                        .with(user(principal("ADMIN", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("标书撰写")))
                .andExpect(content().string(containsString("仅供应商可在投标工作台")))
                .andExpect(content().string(containsString("只读")))
                .andExpect(content().string(not(containsString("action=\"/workbench/bid/writing/prepare\""))))
                .andExpect(content().string(not(containsString("action=\"/workbench/bid/writing/facts\""))))
                .andExpect(content().string(not(containsString("action=\"/workbench/bid/writing/check\""))));

        mvc.perform(post("/workbench/bid/writing/prepare")
                        .param("projectId", "project_001")
                        .param("subject", "北京示例科技有限公司")
                        .with(user(principal("ADMIN", "project_001")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrlPattern("/workbench/bid/writing*"))
                .andExpect(flash().attribute("error", containsString("无权执行该操作")));
        mvc.perform(post("/workbench/bid/writing/chat")
                        .param("projectId", "project_001")
                        .param("subject", "北京示例科技有限公司")
                        .param("message", "开始写标书")
                        .with(user(principal("ADMIN", "project_001")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("error", containsString("无权执行该操作")));
        mvc.perform(post("/workbench/bid/writing/facts")
                        .param("projectId", "project_001")
                        .param("subject", "北京示例科技有限公司")
                        .param("factKey", "project_name")
                        .with(user(principal("ADMIN", "project_001")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("error", containsString("无权执行该操作")));
        verify(writing, never()).prepare(any(), any(), any(), any(), any());
        verify(writing, never()).saveFact(any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void writingWriteEndpointsRejectedForInternalTenderRoles() throws Exception {
        for (String role : List.of("SUBMITTER", "APPROVER", "ANALYST")) {
            PilotUserPrincipal user = principal(role, "project_001");
            mvc.perform(post("/workbench/bid/writing/prepare")
                            .param("projectId", "project_001")
                            .param("subject", "北京示例科技有限公司")
                            .with(user(user))
                            .with(csrf()))
                    .andExpect(status().is3xxRedirection())
                    .andExpect(redirectedUrlPattern("/workbench/bid/writing*"))
                    .andExpect(flash().attribute("error", containsString("无权执行该操作")));
            mvc.perform(post("/workbench/bid/writing/chat")
                            .param("projectId", "project_001")
                            .param("subject", "北京示例科技有限公司")
                            .param("message", "开始写标书")
                            .with(user(user))
                            .with(csrf()))
                    .andExpect(status().is3xxRedirection())
                    .andExpect(flash().attribute("error", containsString("无权执行该操作")));
            mvc.perform(post("/workbench/bid/writing/facts")
                            .param("projectId", "project_001")
                            .param("subject", "北京示例科技有限公司")
                            .param("factKey", "project_name")
                            .with(user(user))
                            .with(csrf()))
                    .andExpect(status().is3xxRedirection())
                    .andExpect(flash().attribute("error", containsString("无权执行该操作")));
            mvc.perform(post("/workbench/bid/writing/chapters/wch_1/generate")
                            .param("projectId", "project_001")
                            .param("subject", "北京示例科技有限公司")
                            .with(user(user))
                            .with(csrf()))
                    .andExpect(status().is3xxRedirection())
                    .andExpect(flash().attribute("error", containsString("无权执行该操作")));
            mvc.perform(post("/workbench/bid/writing/chapters/wch_1/save")
                            .param("projectId", "project_001")
                            .param("subject", "北京示例科技有限公司")
                            .param("content", "手工修改")
                            .with(user(user))
                            .with(csrf()))
                    .andExpect(status().is3xxRedirection())
                    .andExpect(flash().attribute("error", containsString("无权执行该操作")));
            mvc.perform(post("/workbench/bid/writing/chapters/wch_1/restore")
                            .param("projectId", "project_001")
                            .param("subject", "北京示例科技有限公司")
                            .param("versionId", "wvr_1")
                            .with(user(user))
                            .with(csrf()))
                    .andExpect(status().is3xxRedirection())
                    .andExpect(flash().attribute("error", containsString("无权执行该操作")));
            mvc.perform(post("/workbench/bid/writing/check")
                            .param("projectId", "project_001")
                            .param("subject", "北京示例科技有限公司")
                            .with(user(user))
                            .with(csrf()))
                    .andExpect(status().is3xxRedirection())
                    .andExpect(flash().attribute("error", containsString("无权执行该操作")));
        }
        verify(writing, never()).view(any(), any(), any());
        verify(writing, never()).prepare(any(), any(), any(), any(), any());
        verify(writing, never()).saveFact(any(), any(), any(), any(), any(), any(), any(), any());
        verify(writing, never()).generateChapter(any(), any(), any(), any(), any(), any());
        verify(writing, never()).saveManual(any(), any(), any(), any(), any(), any());
        verify(writing, never()).restoreVersion(any(), any(), any(), any(), any(), any());
        verify(writing, never()).checkConsistency(any(), any(), any());
    }

    @Test
    void writingChapterGenerateNotifiesModelAndDegradation() throws Exception {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("generated", true);
        result.put("versionNo", 1);
        result.put("wordCount", 1280);
        result.put("modelSummary", "baidu/qwen38-27b");
        result.put("degradedReasons", List.of("未配置千帆知识库 OpenAPI（仅使用条款底账与项目事实）"));
        when(writing.generateChapter("tenant_001", "project_001", "北京示例科技有限公司", "wch_1",
                "突出本地服务团队", "测试SUPPLIER")).thenReturn(result);

        mvc.perform(post("/workbench/bid/writing/chapters/wch_1/generate")
                        .param("projectId", "project_001")
                        .param("subject", "北京示例科技有限公司")
                        .param("instruction", "突出本地服务团队")
                        .with(user(principal("SUPPLIER", "project_001")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrlPattern("/workbench/bid/writing?subject=*"))
                .andExpect(flash().attribute("notice", containsString("章节已生成：v1（1280 字）")))
                .andExpect(flash().attribute("notice", containsString("baidu/qwen38-27b")))
                .andExpect(flash().attribute("notice", containsString("未配置千帆知识库")));
        verify(persistence).recordAudit(eq("tenant_001"), eq("user_001"), eq("HUMAN"),
                eq("BID_WRITING_CHAPTER_GENERATE"), eq("wch_1"), any());
    }

    @Test
    void writingFactSaveAndCheckForSupplier() throws Exception {
        when(writing.saveFact("tenant_001", "project_001", "北京示例科技有限公司", "project_name",
                "项目名称", "金隅新项目", "confirmed", "测试SUPPLIER"))
                .thenReturn(Map.of("factKey", "project_name", "factLabel", "项目名称",
                        "factValue", "金隅新项目", "status", "confirmed"));

        mvc.perform(post("/workbench/bid/writing/facts")
                        .param("projectId", "project_001")
                        .param("subject", "北京示例科技有限公司")
                        .param("factKey", "project_name")
                        .param("factLabel", "项目名称")
                        .param("factValue", "金隅新项目")
                        .param("status", "confirmed")
                        .with(user(principal("SUPPLIER", "project_001")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("notice", containsString("事实已保存：项目名称")));
        verify(persistence).recordAudit(eq("tenant_001"), eq("user_001"), eq("HUMAN"),
                eq("BID_WRITING_FACT_SAVE"), eq("北京示例科技有限公司"), any());

        when(writing.checkConsistency("tenant_001", "project_001", "北京示例科技有限公司"))
                .thenReturn(Map.of("issuesTotal", 3,
                        "bySeverity", Map.of("HIGH", 1, "MEDIUM", 1, "LOW", 1),
                        "coverage", Map.of("pct", 88.5)));

        mvc.perform(post("/workbench/bid/writing/check")
                        .param("projectId", "project_001")
                        .param("subject", "北京示例科技有限公司")
                        .with(user(principal("SUPPLIER", "project_001")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("notice", containsString("一致性自检完成：共 3 项问题")))
                .andExpect(flash().attribute("notice", containsString("88.5%")))
                .andExpect(flash().attribute("notice", containsString("高 1")));
        verify(persistence).recordAudit(eq("tenant_001"), eq("user_001"), eq("HUMAN"),
                eq("BID_WRITING_CHECK"), eq("北京示例科技有限公司"), any());
    }

    @Test
    void writingReportAndExports() throws Exception {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("subject", "北京示例科技有限公司");
        report.put("projectId", "project_001");
        report.put("generatedAt", "2026-12-19 10:00:00");
        report.put("method", "规则一致性检查");
        report.put("disclaimer", "仅供参考");
        report.put("summary", Map.of("chaptersTotal", 2, "generated", 1, "wordsTotal", 1200,
                "factsPending", 1, "issuesTotal", 1, "coveragePct", 50.0));
        report.put("chapters", List.of());
        report.put("issues", List.of());
        report.put("uncoveredClauses", List.of());
        when(writing.report("tenant_001", "project_001", "北京示例科技有限公司")).thenReturn(report);

        mvc.perform(get("/workbench/bid/writing/report")
                        .param("projectId", "project_001")
                        .param("subject", "北京示例科技有限公司")
                        .with(user(principal("SUPPLIER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
                .andExpect(content().string(containsString("投标文件撰写自检报告")))
                .andExpect(content().string(containsString("北京示例科技有限公司")));

        when(writing.draftTitle("tenant_001", "project_001", "北京示例科技有限公司"))
                .thenReturn("金隅试点项目 投标文件");
        when(writing.docx("tenant_001", "project_001", "北京示例科技有限公司"))
                .thenReturn(new byte[] {1, 2, 3});

        mvc.perform(get("/workbench/bid/writing/export")
                        .param("projectId", "project_001")
                        .param("subject", "北京示例科技有限公司")
                        .param("format", "docx")
                        .with(user(principal("SUPPLIER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().contentType(
                        "application/vnd.openxmlformats-officedocument.wordprocessingml.document"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .string("Content-Disposition", containsString("attachment")));

        when(writing.markdown("tenant_001", "project_001", "北京示例科技有限公司"))
                .thenReturn("# 金隅试点项目 投标文件\n\n## 技术方案\n\n正文");
        mvc.perform(get("/workbench/bid/writing/export")
                        .param("projectId", "project_001")
                        .param("subject", "北京示例科技有限公司")
                        .param("format", "md")
                        .with(user(principal("SUPPLIER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.parseMediaType("text/markdown")))
                .andExpect(content().string(containsString("# 金隅试点项目 投标文件")));
    }

    @Test
    void writingPageShowsFactsChaptersVersionsAndEscapesContent() throws Exception {
        when(reviews.bidderList("tenant_001", "project_001"))
                .thenReturn(Map.of("bidders", List.of(bidder("北京示例科技有限公司"))));
        Map<String, Object> view = writingEmptyView();
        view.put("hasDraft", true);
        Map<String, Object> draft = new LinkedHashMap<>();
        draft.put("draftId", "wdr_1");
        draft.put("subject", "北京示例科技有限公司");
        draft.put("title", "金隅试点项目 投标文件");
        draft.put("outlineSource", "tender_format");
        draft.put("outlineSourceLabel", "招标文件格式优先");
        draft.put("outlineNotes", "来源：招标文件格式章节");
        draft.put("createdByName", "测试SUPPLIER");
        draft.put("createdAt", "2026-12-19 09:00:00");
        view.put("draft", draft);
        Map<String, Object> fact = new LinkedHashMap<>();
        fact.put("factKey", "project_name");
        fact.put("factLabel", "项目名称");
        fact.put("factValue", "金隅试点项目");
        fact.put("status", "pending");
        fact.put("statusLabel", "待确认");
        fact.put("source", "项目登记");
        view.put("facts", List.of(fact));
        Map<String, Object> outline = new LinkedHashMap<>();
        outline.put("chapterId", "wch_1");
        outline.put("chapterNo", 1);
        outline.put("title", "技术方案<script>alert(1)</script>");
        outline.put("chapterType", "locked_outline");
        outline.put("typeLabel", "扩写章");
        outline.put("statusLabel", "已生成");
        outline.put("brief", "按招标要求扩写");
        outline.put("needsReview", false);
        outline.put("templateMissing", false);
        outline.put("currentVersionId", "wvr_2");
        outline.put("versionNo", 2);
        outline.put("wordCount", 800);
        outline.put("content", "## 技术方案\n\n本公司承诺按要求实施。");
        Map<String, Object> v2 = new LinkedHashMap<>();
        v2.put("versionId", "wvr_2");
        v2.put("versionNo", 2);
        v2.put("changeSource", "rewrite");
        v2.put("changeLabel", "按意见改写");
        v2.put("wordCount", 800);
        v2.put("instruction", "突出本地服务");
        v2.put("modelSummary", "baidu/qwen38-27b");
        v2.put("createdAt", "2026-12-19 10:00:00");
        v2.put("preview", "## 技术方案 本公司承诺");
        Map<String, Object> v1 = new LinkedHashMap<>(v2);
        v1.put("versionId", "wvr_1");
        v1.put("versionNo", 1);
        v1.put("changeLabel", "模型生成");
        outline.put("versions", List.of(v2, v1));
        Map<String, Object> template = new LinkedHashMap<>();
        template.put("chapterId", "wch_2");
        template.put("chapterNo", 2);
        template.put("title", "投标函");
        template.put("chapterType", "locked_template");
        template.put("typeLabel", "格式模板章");
        template.put("statusLabel", "待生成");
        template.put("brief", "按招标原文复制");
        template.put("needsReview", false);
        template.put("templateMissing", false);
        template.put("currentVersionId", null);
        template.put("versionNo", null);
        template.put("wordCount", 0);
        template.put("content", "");
        template.put("versions", List.of());
        view.put("chapters", List.of(outline, template));
        Map<String, Object> writingSummary = new LinkedHashMap<>();
        writingSummary.put("chaptersTotal", 2);
        writingSummary.put("generated", 1);
        writingSummary.put("planned", 1);
        writingSummary.put("wordsTotal", 800);
        writingSummary.put("factsTotal", 1);
        writingSummary.put("factsConfirmed", 0);
        writingSummary.put("factsPending", 1);
        writingSummary.put("issuesTotal", 1);
        writingSummary.put("coveragePct", 66.7);
        writingSummary.put("coverageCovered", 2);
        writingSummary.put("coverageTotal", 3);
        view.put("summary", writingSummary);
        view.put("coverage", Map.of("total", 3, "covered", 2, "pct", 66.7));
        view.put("issues", List.of(Map.of("severity", "HIGH", "severityLabel", "高", "typeLabel", "事实缺失",
                "issueText", "已确认事实未出现", "evidence", "项目名称")));
        view.put("uncoveredClauses", List.of(Map.of("code", "1.1", "categoryLabel", "资格要求",
                "title", "营业执照", "body", "须提供营业执照", "locator", "第一章")));
        when(writing.view("tenant_001", "project_001", "北京示例科技有限公司")).thenReturn(view);

        mvc.perform(get("/workbench/bid/writing")
                        .param("projectId", "project_001")
                        .param("subject", "北京示例科技有限公司")
                        .with(user(principal("SUPPLIER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("事实确认")))
                .andExpect(content().string(containsString("project_name")))
                .andExpect(content().string(containsString("技术方案&lt;script&gt;alert(1)&lt;/script&gt;")))
                .andExpect(content().string(not(containsString("<script>alert"))))
                .andExpect(content().string(containsString("action=\"/workbench/bid/writing/chapters/wch_1/generate\"")))
                .andExpect(content().string(containsString("按意见重写")))
                .andExpect(content().string(containsString("保存人工版本")))
                .andExpect(content().string(containsString("还原为新版本")))
                .andExpect(content().string(containsString("按招标原文生成")))
                .andExpect(content().string(containsString("执行一致性检查")))
                .andExpect(content().string(containsString("招标条款覆盖率")))
                .andExpect(content().string(containsString("/workbench/bid/writing/report?subject=")))
                .andExpect(content().string(containsString("format=docx")))
                .andExpect(content().string(not(containsString("<script>"))));
    }

    @Test
    void bidWorkbenchNoLongerShowsEnterpriseMaterialsLinkOrTab() throws Exception {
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
        when(projects.listSummaries(eq("tenant_001"), isNull(), eq(50))).thenReturn(List.of());

        for (String role : List.of("SUBMITTER", "APPROVER", "ANALYST")) {
            mvc.perform(get("/workbench/bid").with(user(principal(role, "project_001"))))
                    .andExpect(status().isOk())
                    .andExpect(content().string(not(containsString("/workbench/bid/materials"))))
                    .andExpect(content().string(not(containsString("企业资料维护"))));
        }
        for (String role : List.of("SUPPLIER", "ADMIN")) {
            mvc.perform(get("/workbench/bid").with(user(principal(role, "project_001"))))
                    .andExpect(status().isOk())
                    .andExpect(content().string(not(containsString("/workbench/bid/materials"))))
                    .andExpect(content().string(not(containsString(">企业资料</a>"))))
                    .andExpect(content().string(containsString("href=\"/workbench/materials\"")))
                    .andExpect(content().string(containsString("企业资料维护")));
        }
    }

    @Test
    void legacyBidMaterialsUrlRedirectsToIndependentEnterpriseMaterialsPage() throws Exception {
        mvc.perform(get("/workbench/bid/materials")
                        .param("projectId", "project_001")
                        .with(user(principal("SUPPLIER", "project_001"))))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/workbench/materials"));
    }

    @Test
    void documentsPageShowsLatestAiAnalysisResultAndEntryForParsedFiles() throws Exception {
        com.inloe.poc.bid.BidDocumentView parsed = new com.inloe.poc.bid.BidDocumentView(
                "doc_1", "tenant_001", "project_001", "招标文件.pdf", "tender", null, "V1.0",
                "application/pdf", 2048L, "hash", "key", "READY", "PARSED", 5, null,
                java.time.LocalDateTime.of(2026, 12, 22, 10, 0));
        com.inloe.poc.bid.BidDocumentView second = new com.inloe.poc.bid.BidDocumentView(
                "doc_2", "tenant_001", "project_001", "补遗文件.pdf", "addendum", null, "V1.0",
                "application/pdf", 1024L, "hash2", "key2", "READY", "PARSED", 2, null,
                java.time.LocalDateTime.of(2026, 12, 22, 11, 0));
        when(documents.list(eq("tenant_001"), eq("project_001"), any(), any(), anyInt()))
                .thenReturn(List.of(parsed, second));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schemaVersion", "tender-analysis/v1.1");
        result.put("summary", "识别到 3 项资格要求");
        result.put("qualifications", List.of());
        Map<String, Object> analysis = new LinkedHashMap<>();
        analysis.put("documentId", "doc_1");
        analysis.put("taskId", "task_ai_1");
        analysis.put("state", "COMPLETED");
        analysis.put("result", result);
        when(documentTasks.latestByDocument("tenant_001", "project_001", List.of("doc_1", "doc_2")))
                .thenReturn(Map.of("doc_1", analysis));

        mvc.perform(get("/workbench/bid/documents")
                        .with(user(principal("SUBMITTER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("AI 分析")))
                .andExpect(content().string(containsString("已完成")))
                .andExpect(content().string(containsString("识别到 3 项资格要求")))
                .andExpect(content().string(containsString("查看 AI 分析结果")))
                .andExpect(content().string(containsString("/workbench/tasks/task_ai_1")))
                .andExpect(content().string(containsString("/workbench/tasks?documentId=doc_2")))
                .andExpect(content().string(containsString("发起 AI 分析")))
                .andExpect(content().string(not(containsString("<script>"))));
    }

    @Test
    void documentsPageAnalysisDoNotShowEntryForApproverOrPendingTask() throws Exception {
        com.inloe.poc.bid.BidDocumentView parsed = new com.inloe.poc.bid.BidDocumentView(
                "doc_1", "tenant_001", "project_001", "招标文件.pdf", "tender", null, "V1.0",
                "application/pdf", 2048L, "hash", "key", "READY", "PARSED", 5, null,
                java.time.LocalDateTime.of(2026, 12, 22, 10, 0));
        when(documents.list(eq("tenant_001"), eq("project_001"), any(), any(), anyInt()))
                .thenReturn(List.of(parsed));
        Map<String, Object> analysis = new LinkedHashMap<>();
        analysis.put("documentId", "doc_1");
        analysis.put("taskId", "task_ai_wait");
        analysis.put("state", "WAITING_APPROVAL");
        analysis.put("result", null);
        when(documentTasks.latestByDocument("tenant_001", "project_001", List.of("doc_1")))
                .thenReturn(Map.of("doc_1", analysis));

        mvc.perform(get("/workbench/bid/documents")
                        .with(user(principal("APPROVER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("待审批")))
                .andExpect(content().string(containsString("待审批通过后写入")))
                .andExpect(content().string(not(containsString("发起 AI 分析"))))
                .andExpect(content().string(not(containsString("再次分析"))));
    }

    @Test
    void tenderCheckPageShowsReadyViolationsAndUnjudged() throws Exception {
        when(tenderCheck.view("tenant_001", "project_001", "doc_1")).thenReturn(tenderCheckReadyView());

        mvc.perform(get("/workbench/bid/tender-check")
                        .param("projectId", "project_001")
                        .param("documentId", "doc_1")
                        .with(user(principal("SUBMITTER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("招标文件发布前合规检查")))
                .andExpect(content().string(containsString("采购文件审核负面清单")))
                .andExpect(content().string(containsString("不通过")))
                .andExpect(content().string(containsString("存在 1 项致命/严重违规")))
                .andExpect(content().string(containsString("不得设置特定品牌")))
                .andExpect(content().string(containsString("第一章")))
                .andExpect(content().string(containsString("必须采用品牌A")))
                .andExpect(content().string(containsString("删除品牌指定")))
                .andExpect(content().string(containsString("待人工复核")))
                .andExpect(content().string(containsString("一般逻辑校验（1）")))
                .andExpect(content().string(containsString("商务分与技术分合计不足100分")))
                .andExpect(content().string(containsString("分值合计")))
                .andExpect(content().string(containsString("商务分30分、技术分50分")))
                .andExpect(content().string(containsString("第三章 评分办法")))
                .andExpect(content().string(containsString("各分项满分之和应等于总分100分")))
                .andExpect(content().string(containsString("核对并补足分值")))
                .andExpect(content().string(containsString("一般逻辑问题：致命 0 / 严重 1")))
                .andExpect(content().string(containsString("按当前清单重新检查")))
                .andExpect(content().string(containsString("action=\"/workbench/bid/tender-check/run\"")))
                .andExpect(content().string(not(containsString("<script>"))));
    }

    @Test
    void tenderCheckPageWithoutReadyResultShowsRunAction() throws Exception {
        Map<String, Object> view = tenderCheckBaseView();
        view.put("state", "NEED_RUN");
        view.put("stateLabel", "尚未检查");
        view.put("stateMessage", "该招标文件尚未按当前标注清单执行检查，点击「开始发布前检查」生成合规结论。");
        view.put("ready", false);
        when(tenderCheck.view("tenant_001", "project_001", null)).thenReturn(view);

        mvc.perform(get("/workbench/bid/tender-check")
                        .param("projectId", "project_001")
                        .with(user(principal("SUBMITTER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("尚未检查")))
                .andExpect(content().string(containsString("开始发布前检查")));
    }

    @Test
    void tenderCheckRunningPageAutoRefreshesAndFailedPageExplainsTimeout() throws Exception {
        Map<String, Object> running = tenderCheckBaseView();
        running.put("state", "RUNNING");
        running.put("stateLabel", "检查中");
        running.put("stateMessage", "正在按标注清单逐条检查招标文件，请稍后刷新查看结果。");
        when(tenderCheck.view("tenant_001", "project_001", "doc_1")).thenReturn(running);

        mvc.perform(get("/workbench/bid/tender-check")
                        .param("projectId", "project_001")
                        .param("documentId", "doc_1")
                        .with(user(principal("SUBMITTER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("<meta http-equiv=\"refresh\" content=\"5\">")))
                .andExpect(content().string(containsString("页面每 5 秒自动刷新")));

        Map<String, Object> failed = tenderCheckBaseView();
        failed.put("state", "FAILED");
        failed.put("stateLabel", "上次检查未完成");
        failed.put("stateMessage", "上次检查状态为 超时（GW_TASK_TIMEOUT），请重新发起检查。");
        failed.put("task", Map.of("taskId", "task_tc_1", "state", "TIMEOUT",
                "stateLabel", "超时", "errorCode", "GW_TASK_TIMEOUT"));
        when(tenderCheck.view("tenant_001", "project_001", "doc_1")).thenReturn(failed);

        mvc.perform(get("/workbench/bid/tender-check")
                        .param("projectId", "project_001")
                        .param("documentId", "doc_1")
                        .with(user(principal("SUBMITTER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("上次检查未完成")))
                .andExpect(content().string(containsString("超时（GW_TASK_TIMEOUT）")))
                .andExpect(content().string(containsString("按当前清单重新检查")))
                .andExpect(content().string(not(containsString("http-equiv=\"refresh\""))));
    }

    @Test
    void tenderCheckPageDeniedForSupplierAndReadOnlyForApprover() throws Exception {
        mvc.perform(get("/workbench/bid/tender-check")
                        .param("projectId", "project_001")
                        .with(user(principal("SUPPLIER", "project_001"))))
                .andExpect(status().isForbidden())
                .andExpect(content().string(containsString("不可访问招标工作台评标页面")));
        verify(tenderCheck, never()).view(any(), any(), any());

        Map<String, Object> view = tenderCheckReadyView();
        when(tenderCheck.view("tenant_001", "project_001", null)).thenReturn(view);
        mvc.perform(get("/workbench/bid/tender-check")
                        .param("projectId", "project_001")
                        .with(user(principal("APPROVER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("当前角色仅可查看检查结果")))
                .andExpect(content().string(not(containsString("action=\"/workbench/bid/tender-check/run\""))));
    }

    @Test
    void tenderCheckRunStartsTaskAndAudits() throws Exception {
        when(tenderCheck.start(eq("tenant_001"), eq("project_001"), eq("doc_1"), any()))
                .thenReturn(Map.of("taskId", "task_tc_1", "documentId", "doc_1",
                        "profileId", "ann_1", "version", 2));

        mvc.perform(post("/workbench/bid/tender-check/run")
                        .param("projectId", "project_001")
                        .param("documentId", "doc_1")
                        .with(user(principal("SUBMITTER", "project_001")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/workbench/bid/tender-check?documentId=doc_1"))
                .andExpect(flash().attribute("notice", containsString("已发起招标文件发布前合规检查")));
        verify(tenderCheck).start(eq("tenant_001"), eq("project_001"), eq("doc_1"), any());
        verify(persistence).recordAudit(eq("tenant_001"), eq("user_001"), eq("HUMAN"),
                eq("BID_TENDER_CHECK_RUN"), eq("doc_1"), any());
    }

    @Test
    void tenderCheckRunRejectedForApproverAndSupplier() throws Exception {
        mvc.perform(post("/workbench/bid/tender-check/run")
                        .param("projectId", "project_001")
                        .param("documentId", "doc_1")
                        .with(user(principal("APPROVER", "project_001")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("error", containsString("无权执行该操作")));
        mvc.perform(post("/workbench/bid/tender-check/run")
                        .param("projectId", "project_001")
                        .param("documentId", "doc_1")
                        .with(user(principal("SUPPLIER", "project_001")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attributeExists("error"));
        verify(tenderCheck, never()).start(any(), any(), any(), any());
    }

    @Test
    void overviewShowsThreeStagesWithAiSummariesAndActions() throws Exception {
        when(documents.list(eq("tenant_001"), eq("project_001"), any(), any(), anyInt()))
                .thenReturn(List.of(stageDoc("doc_1", "tender", null, "PARSED")));
        when(documents.count("tenant_001", "project_001")).thenReturn(1L);
        when(clauses.indexMatrix("tenant_001", "project_001", true))
                .thenReturn(Map.of("themes", List.of(), "categories", List.of(), "grandTotal", 12));
        when(reviews.listFindings(eq("tenant_001"), eq("project_001"), any(), any(), any(), any(), any(),
                any(), any(), anyInt()))
                .thenReturn(Map.of("findings", List.of(), "summary", Map.of("total", 4, "pendingReview", 2)));
        when(exports.listArtifacts(eq("tenant_001"), eq("project_001"), any(), anyInt()))
                .thenReturn(Map.of("artifacts", List.of()));
        when(projects.findName("tenant_001", "project_001")).thenReturn(Optional.of("金隅试点项目"));
        when(tenderCheck.view("tenant_001", "project_001", null)).thenReturn(tenderCheckReadyView());
        when(reviews.bidderList("tenant_001", "project_001")).thenReturn(Map.of("bidders",
                List.of(stageBidder("甲供应商"), stageBidder("乙供应商"))));
        when(collusion.scan("tenant_001", "project_001")).thenReturn(collusionReadyView(false));
        when(flows.list(any(), eq("project_001"), eq(100))).thenReturn(Map.of("flows",
                List.of(flowRow("flw_1", "COMPLETED", "已完成"))));

        mvc.perform(get("/workbench/bid").with(user(principal("SUBMITTER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("招标工作台")))
                .andExpect(content().string(containsString("① 招标文件审查")))
                .andExpect(content().string(containsString("② 响应与围串标")))
                .andExpect(content().string(containsString("③ 供应商评标")))
                .andExpect(content().string(containsString("stage-grid")))
                .andExpect(content().string(containsString("AI 分析")))
                .andExpect(content().string(containsString("AI 合规审查")))
                .andExpect(content().string(containsString("重新 AI 合规审查")))
                .andExpect(content().string(containsString("存在高关注线索")))
                .andExpect(content().string(containsString("联系电话交叉一致")))
                .andExpect(content().string(containsString("一般逻辑：商务分与技术分合计不足100分")))
                .andExpect(content().string(containsString("AI 核验响应与围串标")))
                .andExpect(content().string(containsString("评标报告：")))
                .andExpect(content().string(containsString("name=\"_csrf\"")))
                .andExpect(content().string(not(containsString("<script>"))));
    }

    @Test
    void overviewWithoutBiddersShowsStageTwoAndThreeEmptyStates() throws Exception {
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
        when(tenderCheck.view("tenant_001", "project_001", null)).thenReturn(tenderCheckBaseView());
        when(reviews.bidderList("tenant_001", "project_001")).thenReturn(Map.of("bidders", List.of()));
        when(collusion.scan("tenant_001", "project_001")).thenReturn(Map.of(
                "state", "NO_BIDDERS", "stateLabel", "尚未登记投标文件",
                "stateMessage", "项目里还没有带投标人全称的投标文件/报价清单，无法执行围串标检查。",
                "signalCount", 0, "scannedBlocks", 0, "aiFindingCount", 0,
                "limitations", "仅基于已解析文本层"));
        when(flows.list(any(), eq("project_001"), eq(100))).thenReturn(Map.of("flows", List.of()));

        mvc.perform(get("/workbench/bid").with(user(principal("SUBMITTER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("待登记投标文件")))
                .andExpect(content().string(containsString("等待投标文件")))
                .andExpect(content().string(containsString("待投标文件")))
                .andExpect(content().string(containsString("等待可评投标人")));
    }

    @Test
    void stageTenderPageShowsRailAiStatusAndReport() throws Exception {
        when(documents.list(eq("tenant_001"), eq("project_001"), any(), any(), anyInt()))
                .thenReturn(List.of(stageDoc("doc_1", "tender", null, "PARSED")));
        when(clauses.indexMatrix("tenant_001", "project_001", true))
                .thenReturn(Map.of("themes", List.of(), "categories", List.of(), "grandTotal", 12));
        when(reviews.listFindings(eq("tenant_001"), eq("project_001"), any(), any(), any(), any(), any(),
                any(), any(), anyInt()))
                .thenReturn(Map.of("findings", List.of(), "summary", Map.of("total", 4, "pendingReview", 2)));
        when(tenderCheck.view("tenant_001", "project_001", "doc_1")).thenReturn(tenderCheckReadyView());

        mvc.perform(get("/workbench/bid/stage/tender")
                        .param("projectId", "project_001")
                        .param("documentId", "doc_1")
                        .with(user(principal("SUBMITTER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("阶段一 · 招标文件审查")))
                .andExpect(content().string(containsString("stage-rail")))
                .andExpect(content().string(containsString("审查对象与 AI 合规审查")))
                .andExpect(content().string(containsString("不得设置特定品牌")))
                .andExpect(content().string(containsString("一般逻辑校验（1）")))
                .andExpect(content().string(containsString("商务分与技术分合计不足100分")))
                .andExpect(content().string(containsString("采购文件审核负面清单")))
                .andExpect(content().string(containsString("下一阶段：投标响应与围串标")))
                .andExpect(content().string(not(containsString("<script>"))));
    }

    @Test
    void supplierCannotOpenInternalStagePages() throws Exception {
        mvc.perform(get("/workbench/bid/stage/tender")
                        .param("projectId", "project_001")
                        .with(user(principal("SUPPLIER", "project_001"))))
                .andExpect(status().isForbidden());
        mvc.perform(get("/workbench/bid/stage/bidders")
                        .param("projectId", "project_001")
                        .with(user(principal("SUPPLIER", "project_001"))))
                .andExpect(status().isForbidden());
        mvc.perform(get("/workbench/bid/collusion")
                        .param("projectId", "project_001")
                        .with(user(principal("SUPPLIER", "project_001"))))
                .andExpect(status().isForbidden());
    }

    @Test
    void stageBiddersPageShowsBiddersSignalsAndRunForm() throws Exception {
        when(reviews.bidderList("tenant_001", "project_001")).thenReturn(Map.of("bidders",
                List.of(stageBidder("甲供应商"), stageBidder("乙供应商"))));
        when(collusion.scan("tenant_001", "project_001")).thenReturn(collusionReadyView(false));
        when(reviews.listFindings(eq("tenant_001"), eq("project_001"), any(), any(), any(), any(), any(),
                any(), any(), anyInt()))
                .thenReturn(Map.of("findings", List.of(Map.of(
                        "subject", "甲供应商", "checkCode", "A05", "verdict", "violated",
                        "severity", "HIGH", "status", "open", "clauseCode", "2.1",
                        "clauseTitle", "营业执照", "evidence", "未找到营业执照")),
                        "summary", Map.of("total", 1, "pendingReview", 1)));

        mvc.perform(get("/workbench/bid/stage/bidders")
                        .param("projectId", "project_001")
                        .with(user(principal("SUBMITTER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("阶段二 · 投标方响应与围串标检查")))
                .andExpect(content().string(containsString("stage-rail")))
                .andExpect(content().string(containsString("甲供应商")))
                .andExpect(content().string(containsString("乙供应商")))
                .andExpect(content().string(containsString("联系电话交叉一致")))
                .andExpect(content().string(containsString("AI 核验响应与围串标")))
                .andExpect(content().string(containsString("运行阶段二 AI 核验")))
                .andExpect(content().string(containsString("未找到营业执照")))
                .andExpect(content().string(containsString("围串标检查")));
    }

    @Test
    void submitterCanRunStageTwoAnalysisAndAuditIt() throws Exception {
        when(reviews.bidderList("tenant_001", "project_001")).thenReturn(Map.of("bidders",
                List.of(stageBidder("甲供应商"), stageBidder("乙供应商"))));
        when(precheck.run("tenant_001", "project_001", "甲供应商", null, false))
                .thenReturn(Map.of("clausesChecked", 3, "documentIssues", 1));
        when(precheck.run("tenant_001", "project_001", "乙供应商", null, false))
                .thenReturn(Map.of("clausesChecked", 4, "documentIssues", 0));
        when(collusion.scan("tenant_001", "project_001")).thenReturn(collusionReadyView(false));

        mvc.perform(post("/workbench/bid/stage2/run")
                        .param("projectId", "project_001")
                        .with(user(principal("SUBMITTER", "project_001")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/workbench/bid/stage/bidders"))
                .andExpect(flash().attribute("notice", containsString("已核验 2 家投标人")))
                .andExpect(flash().attribute("notice", containsString("围串标线索 2 条")));

        verify(precheck).run("tenant_001", "project_001", "乙供应商", null, false);
        verify(persistence).recordAudit(eq("tenant_001"), eq("user_001"), eq("HUMAN"),
                eq("BID_STAGE2_ANALYZE"), eq("project_001"), any());
    }

    @Test
    void approverAndSupplierCannotRunStageTwoAnalysis() throws Exception {
        mvc.perform(post("/workbench/bid/stage2/run")
                        .param("projectId", "project_001")
                        .with(user(principal("APPROVER", "project_001")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/workbench/bid/stage/bidders"))
                .andExpect(flash().attribute("error", containsString("无权执行该操作")));
        mvc.perform(post("/workbench/bid/stage2/run")
                        .param("projectId", "project_001")
                        .with(user(principal("SUPPLIER", "project_001")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("error", containsString("无权执行该操作")));

        verifyNoInteractions(precheck);
    }

    @Test
    void collusionPageShowsSignalsAiFindingsAndLimitations() throws Exception {
        when(collusion.scan("tenant_001", "project_001")).thenReturn(collusionReadyView(true));

        mvc.perform(get("/workbench/bid/collusion")
                        .param("projectId", "project_001")
                        .with(user(principal("APPROVER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("围串标检查")))
                .andExpect(content().string(containsString("围串标线索（2）")))
                .andExpect(content().string(containsString("联系电话交叉一致")))
                .andExpect(content().string(containsString("D 类 AI 围串标结论")))
                .andExpect(content().string(containsString("仅基于已解析文本层")))
                .andExpect(content().string(containsString("返回阶段二")));
    }

    @Test
    void stageEvaluationPageShowsFlowProgressAndScoreForm() throws Exception {
        when(reviews.bidderList("tenant_001", "project_001")).thenReturn(Map.of("bidders",
                List.of(stageBidder("甲供应商"), stageBidder("乙供应商"))));
        when(flows.list(any(), eq("project_001"), eq(100))).thenReturn(Map.of("flows",
                List.of(flowRow("flw_1", "AWAITING_RUBRIC", "待确认评分表"))));
        when(flows.get(any(), eq("flw_1"))).thenReturn(workflowDetailFixture("AWAITING_RUBRIC"));

        mvc.perform(get("/workbench/bid/stage/evaluation")
                        .param("projectId", "project_001")
                        .with(user(principal("SUBMITTER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("阶段三 · 供应商评标")))
                .andExpect(content().string(containsString("stage-rail")))
                .andExpect(content().string(containsString("AI 评标流程与阶段进度")))
                .andExpect(content().string(containsString("待确认评分表")))
                .andExpect(content().string(containsString("标书评标流程")))
                .andExpect(content().string(containsString("文档解析")))
                .andExpect(content().string(containsString("评分测算")))
                .andExpect(content().string(containsString("/workbench-flow.js")));
    }

    private static BidDocumentView stageDoc(String id, String kind, String subject, String parseStatus) {
        return new BidDocumentView(id, "tenant_001", "project_001", "招标文件.pdf", kind, subject,
                "v1", "application/pdf", 1024L, "hash_" + id, "key/" + id, "READY", parseStatus,
                10, "rt_" + id, java.time.LocalDateTime.of(2026, 12, 19, 9, 0));
    }

    private static Map<String, Object> stageBidder(String subject) {
        return Map.of("subject", subject, "docCount", 2, "parsed", 2, "blocks", 40);
    }

    private static Map<String, Object> collusionReadyView(boolean withAiFinding) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("state", "READY");
        view.put("stateLabel", "发现 2 条线索");
        view.put("stateMessage", "在 2 家已解析投标人中识别 2 条围串标线索（强关联 2 条），需人工复核。");
        view.put("summary", "在 2 家已解析投标人中识别 2 条围串标线索（强关联 2 条），需人工复核。");
        view.put("bidderCount", 2);
        view.put("parsedBidders", 2);
        view.put("scannedBlocks", 120);
        view.put("signalCount", 2);
        view.put("aiFindingCount", withAiFinding ? 1 : 0);
        view.put("riskLevel", "HIGH");
        view.put("riskLabel", "存在高关注线索");
        view.put("tone", "bad");
        view.put("byLevel", List.of(
                Map.of("level", "Level-1", "label", "强关联线索", "count", 2),
                Map.of("level", "Level-2", "label", "较强关联线索", "count", 0),
                Map.of("level", "Level-3", "label", "疑似相似线索", "count", 0),
                Map.of("level", "Level-4", "label", "弱提示线索", "count", 0)));
        view.put("signals", List.of(
                Map.of("code", "D01", "title", "联系电话交叉一致", "level", "Level-1",
                        "levelLabel", "强关联线索", "summary", "甲供应商、乙供应商 的投标文件出现相同联系电话",
                        "evidence", "甲供应商 · 第 2 页 · 138****0000", "suggestion", "建议核对该联系方式是否为同一经办人"),
                Map.of("code", "D04", "title", "投标文件内容完全一致", "level", "Level-1",
                        "levelLabel", "强关联线索", "summary", "甲供应商、乙供应商 上传了内容哈希相同的投标文件",
                        "evidence", "甲供应商 · 投标文件.pdf", "suggestion", "建议核对上传来源")));
        view.put("aiFindings", withAiFinding
                ? List.of(Map.of("findingId", "fnd_d1", "checkCode", "D02", "subject", "甲供应商",
                        "verdict", "suspect", "verdictLabel", "疑似不满足", "severity", "HIGH",
                        "severityLabel", "高风险", "evidence", "关键人员姓名一致", "suggestion", "人工复核",
                        "status", "open"))
                : List.of());
        view.put("limitations", "仅基于已解析文本层做联系信息、关键人员、文件指纹、文本重合与相互引用比对，"
                + "未覆盖扫描件/图片、股权与人员任职关系；结果仅为线索，须人工复核后定性。");
        return view;
    }

    private static Map<String, Object> flowRow(String flowId, String status, String statusLabel) {
        return Map.of("flowId", flowId, "name", "标书评标流程 · 金隅试点项目", "status", status,
                "statusLabel", statusLabel, "stageLabel", "评标报告", "rubricStatus", "confirmed",
                "createdByName", "测试SUBMITTER", "createdAt", "2026-12-19T10:00:00");
    }

    private static Map<String, Object> tenderCheckBaseView() {
        Map<String, Object> checklist = new LinkedHashMap<>();
        checklist.put("profileId", "ann_1");
        checklist.put("profileName", "采购文件审核负面清单（企业版V2.0）");
        checklist.put("version", 2);
        checklist.put("matchedBy", "DEFAULT");
        checklist.put("matchedByLabel", "租户默认清单");
        checklist.put("itemCount", 113);

        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("documentId", "doc_1");
        doc.put("filename", "招标文件.pdf");
        doc.put("parseStatus", "PARSED");
        doc.put("taskState", "已完成");
        doc.put("checked", true);

        Map<String, Object> view = new LinkedHashMap<>();
        view.put("checklist", checklist);
        view.put("documents", List.of(doc));
        view.put("selectedDocument", doc);
        view.put("task", Map.of("taskId", "task_tc_1", "state", "COMPLETED", "stateLabel", "已完成"));
        view.put("ready", false);
        view.put("state", "NEED_RUN");
        view.put("stateLabel", "尚未检查");
        view.put("stateMessage", "请发起检查");
        view.put("conclusion", null);
        view.put("summary", null);
        view.put("findings", List.of());
        view.put("violations", List.of());
        view.put("unjudged", List.of());
        view.put("compliant", List.of());
        view.put("notApplicable", List.of());
        view.put("logicIssues", List.of());
        view.put("logicSummary", Map.of("total", 0, "blocker", 0, "high", 0, "medium", 0, "low", 0,
                "bySeverity", List.of()));
        view.put("byCategory", List.of());
        view.put("bySeverity", List.of());
        return view;
    }

    private static Map<String, Object> tenderCheckReadyView() {
        Map<String, Object> view = tenderCheckBaseView();
        Map<String, Object> conclusion = new LinkedHashMap<>();
        conclusion.put("code", "FAIL");
        conclusion.put("label", "不通过");
        conclusion.put("tone", "bad");
        conclusion.put("message", "存在 1 项致命/严重违规（致命 1、严重 0）及 1 项致命/严重一般逻辑问题，需整改并复核后再发布。");
        view.put("ready", true);
        view.put("state", "READY");
        view.put("stateLabel", "不通过");
        view.put("stateMessage", "存在 1 项致命/严重违规（致命 1、严重 0）及 1 项致命/严重一般逻辑问题，需整改并复核后再发布。");
        view.put("conclusion", conclusion);
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("total", 3);
        summary.put("violations", 1);
        summary.put("compliant", 1);
        summary.put("notApplicable", 0);
        summary.put("unjudged", 1);
        summary.put("judged", 2);
        summary.put("judgedRate", 0.667);
        summary.put("logicTotal", 1);
        summary.put("logicBlocker", 0);
        summary.put("logicHigh", 1);
        summary.put("logicMedium", 0);
        summary.put("logicLow", 0);
        summary.put("logicBySeverity", List.of(
                Map.of("severity", "BLOCKER", "label", "致命", "count", 0),
                Map.of("severity", "HIGH", "label", "严重", "count", 1),
                Map.of("severity", "MEDIUM", "label", "一般", "count", 0),
                Map.of("severity", "LOW", "label", "建议", "count", 0)));
        summary.put("bySeverity", List.of(
                Map.of("severity", "BLOCKER", "label", "致命", "count", 1),
                Map.of("severity", "HIGH", "label", "严重", "count", 0),
                Map.of("severity", "MEDIUM", "label", "一般", "count", 0),
                Map.of("severity", "LOW", "label", "建议", "count", 0)));
        view.put("summary", summary);
        Map<String, Object> logicIssue = new LinkedHashMap<>();
        logicIssue.put("issueId", "L1");
        logicIssue.put("type", "分值合计");
        logicIssue.put("title", "商务分与技术分合计不足100分");
        logicIssue.put("description", "商务分30分、技术分50分，合计80分，与总分100分差20分");
        logicIssue.put("basis", "各分项满分之和应等于总分100分");
        logicIssue.put("suggestion", "核对并补足分值");
        logicIssue.put("severity", "HIGH");
        logicIssue.put("severityLabel", "🟠 严重");
        logicIssue.put("severityRank", 3);
        logicIssue.put("evidence", List.of(Map.of(
                "section", "第三章 评分办法",
                "page", "18",
                "quote", "商务分30分、技术分50分，满分100分",
                "text", "第三章 评分办法 · P18：商务分30分、技术分50分，满分100分")));
        logicIssue.put("evidenceText", "第三章 评分办法 · P18：商务分30分、技术分50分，满分100分");
        view.put("logicIssues", List.of(logicIssue));
        view.put("logicSummary", Map.of("total", 1, "blocker", 0, "high", 1, "medium", 0, "low", 0,
                "bySeverity", summary.get("logicBySeverity")));
        Map<String, Object> violation = new LinkedHashMap<>();
        violation.put("itemId", "itm_1");
        violation.put("group", "风险-倾向性/排他性");
        violation.put("category", "risk");
        violation.put("categoryLabel", "风险性");
        violation.put("clause", "风险-01");
        violation.put("content", "不得设置特定品牌；依据：《招标投标法实施条例》第三十二条；整改：删除品牌指定");
        violation.put("issue", "不得设置特定品牌");
        violation.put("basis", "依据：《招标投标法实施条例》第三十二条");
        violation.put("advice", "整改：删除品牌指定");
        violation.put("severity", "BLOCKER");
        violation.put("severityLabel", "🔴 致命");
        violation.put("severityRank", 4);
        violation.put("verdict", "hit");
        violation.put("verdictLabel", "存在违规/风险");
        violation.put("note", "指定品牌A");
        violation.put("evidenceSection", "第一章");
        violation.put("evidencePage", "12");
        violation.put("evidenceQuote", "必须采用品牌A");
        violation.put("evidenceText", "第一章 · P12：必须采用品牌A");
        view.put("violations", List.of(violation));
        view.put("byCategory", List.of(Map.of("category", "risk", "label", "风险性",
                "total", 3, "violations", 1, "unjudged", 1)));
        Map<String, Object> unjudged = new LinkedHashMap<>();
        unjudged.put("itemId", "itm_2");
        unjudged.put("group", "合规-01");
        unjudged.put("clause", "合规-02");
        unjudged.put("content", "投标保证金不得超过项目估算价的2%");
        unjudged.put("verdict", "unjudged");
        unjudged.put("note", "原文未提及保证金比例");
        view.put("unjudged", List.of(unjudged));
        Map<String, Object> compliant = new LinkedHashMap<>();
        compliant.put("itemId", "itm_3");
        compliant.put("group", "完整性-01");
        compliant.put("clause", "完整性-01");
        compliant.put("content", "是否载明项目名称");
        compliant.put("verdict", "miss");
        compliant.put("note", "已载明");
        view.put("compliant", List.of(compliant));
        return view;
    }

    private static Map<String, Object> bidder(String subject) {
        return Map.of("subject", subject, "docCount", 2, "parsed", 2);
    }

    private static Map<String, Object> writingEmptyView() {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("subject", "");
        view.put("drafts", List.of());
        view.put("hasDraft", false);
        view.put("facts", List.of());
        view.put("chapters", List.of());
        view.put("issues", List.of());
        view.put("uncoveredClauses", List.of());
        view.put("coverage", Map.of("total", 0, "covered", 0, "pct", 0.0));
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("chaptersTotal", 0);
        summary.put("generated", 0);
        summary.put("planned", 0);
        summary.put("wordsTotal", 0);
        summary.put("factsTotal", 0);
        summary.put("factsConfirmed", 0);
        summary.put("factsPending", 0);
        summary.put("issuesTotal", 0);
        summary.put("coveragePct", 0.0);
        summary.put("coverageCovered", 0);
        summary.put("coverageTotal", 0);
        view.put("summary", summary);
        return view;
    }

    private static Map<String, Object> precheckMatrixWithFinding() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("clauseId", "clc_1");
        row.put("code", "1.1");
        row.put("title", "营业执照");
        row.put("body", "须提供营业执照");
        row.put("locator", "第一章");
        row.put("category", "qualification");
        row.put("categoryLabel", "资格要求");
        row.put("theme", "license");
        row.put("themeLabel", "资质与证照");
        row.put("findingId", "fnd_1");
        row.put("checkCode", "A05");
        row.put("verdict", "violated");
        row.put("verdictLabel", "已验证不满足");
        row.put("severity", "HIGH");
        row.put("severityLabel", "高风险");
        row.put("status", "open");
        row.put("statusLabel", "待复核");
        row.put("needsReview", true);
        row.put("evidence", "未找到营业执照");
        row.put("suggestion", "补齐营业执照");
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("clausesTotal", 1);
        summary.put("checked", 1);
        summary.put("pending", 0);
        summary.put("pendingReview", 1);
        summary.put("issuesTotal", 1);
        Map<String, Object> matrix = new LinkedHashMap<>();
        matrix.put("summary", summary);
        matrix.put("rows", List.of(row));
        matrix.put("issues", List.of(row));
        matrix.put("docIssues", List.of());
        matrix.put("bySeverity", List.of(Map.of("severity", "HIGH", "label", "高风险", "count", 1)));
        matrix.put("method", "统一条款归口底账 × 投标文件证据");
        return matrix;
    }

    private static PilotUserPrincipal principal(String role, String projectId) {
        return new PilotUserPrincipal("user_001", role.toLowerCase() + "_user", "hash",
                "测试" + role, "tenant_001", projectId, role, true, null);
    }
}
