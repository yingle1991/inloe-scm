package com.inloe.poc.web;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrlPattern;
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
import com.inloe.poc.bid.BidUploadService;
import com.inloe.poc.org.OrgScope;
import com.inloe.poc.persistence.TaskPersistence;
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
                "BIDDER", null, "tender", null, java.time.LocalDateTime.of(2026, 12, 7, 9, 0));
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
        when(projects.listSummaries(eq("tenant_001"), isNull(), eq(50))).thenReturn(List.of(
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

    private static PilotUserPrincipal principal(String role, String projectId) {
        return new PilotUserPrincipal("user_001", role.toLowerCase() + "_user", "hash",
                "测试" + role, "tenant_001", projectId, role, true, null);
    }
}
