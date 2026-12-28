package com.inloe.poc.web;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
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
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inloe.poc.auth.LogoutAuditHandler;
import com.inloe.poc.auth.PilotAuthProperties;
import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.auth.SecurityConfig;
import com.inloe.poc.document.DocumentTextExtractor;
import com.inloe.poc.persistence.AuditEntry;
import com.inloe.poc.persistence.AuditPage;
import com.inloe.poc.persistence.TaskAccess;
import com.inloe.poc.persistence.TaskLiveHub;
import com.inloe.poc.persistence.TaskPage;
import com.inloe.poc.persistence.TaskPersistence;
import com.inloe.poc.persistence.TaskSummary;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.client.RestClientException;

/**
 * W3-H1 工作台视图：看板分页筛选、待办与审计的允许/拒绝路径、降级提示与写表单 CSRF。
 */
@WebMvcTest(controllers = WorkbenchController.class)
@Import(SecurityConfig.class)
@EnableConfigurationProperties(PilotAuthProperties.class)
class WorkbenchControllerTest {

    @Autowired
    private MockMvc mvc;

    @MockBean
    private LogoutAuditHandler logoutAuditHandler;

    @MockBean
    private TaskService taskService;

    @MockBean
    private TaskPersistence persistence;

    @MockBean
    private TaskLiveHub liveHub;

    @MockBean
    private ApprovalService approvals;

    @MockBean
    private DocumentTextExtractor extractor;

    @MockBean
    private com.inloe.poc.model.ModelProviderStore modelProviderStore;

    @MockBean
    private com.inloe.poc.model.ModelProviderTester modelProviderTester;

    @MockBean
    private com.inloe.poc.data.DataCredentialStore dataCredentialStore;

    @MockBean
    private com.inloe.poc.org.OrgRepository orgRepository;

    @MockBean
    private com.inloe.poc.org.UserAdminService userAdminService;

    @MockBean
    private com.inloe.poc.bid.flow.BidEvalFlowService bidEvalFlowService;

    @MockBean
    private com.inloe.poc.bid.BidProjectRepository bidProjectRepository;

    @MockBean
    private com.inloe.poc.bid.BidDocumentRepository bidDocumentRepository;

    @Test
    void boardPassesFiltersAndKeepsThemInPagerLinks() throws Exception {
        when(taskService.list(any(), any()))
                .thenReturn(new TaskPage(List.of(summary("task_abc")), 2, 10, 15, true));

        mvc.perform(get("/")
                        .param("page", "2")
                        .param("size", "10")
                        .param("state", "COMPLETED")
                        .with(user(principal("SUBMITTER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("task_abc")))
                .andExpect(content().string(containsString("state=COMPLETED")))
                .andExpect(content().string(containsString("page=3")))
                .andExpect(content().string(containsString("共 15 条")))
                .andExpect(content().string(containsString("name=\"_csrf\"")))
                .andExpect(content().string(not(containsString("<script>"))));

        ArgumentCaptor<TaskListRequest> captor = ArgumentCaptor.forClass(TaskListRequest.class);
        verify(taskService).list(captor.capture(), any());
        org.junit.jupiter.api.Assertions.assertEquals(List.of("COMPLETED"), captor.getValue().states());
        org.junit.jupiter.api.Assertions.assertNull(captor.getValue().projectId());
    }

    @Test
    void boardWithoutStateFilterRendersAllTasks() throws Exception {
        when(taskService.list(any(), any()))
                .thenReturn(new TaskPage(List.of(), 1, 10, 0, false));

        mvc.perform(get("/")
                        .with(user(principal("SUBMITTER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("任务列表")));

        ArgumentCaptor<TaskListRequest> captor = ArgumentCaptor.forClass(TaskListRequest.class);
        verify(taskService).list(captor.capture(), any());
        org.junit.jupiter.api.Assertions.assertTrue(captor.getValue().states().isEmpty());
    }

    @Test
    void boardRejectsUnknownStateWithoutCallingService() throws Exception {
        mvc.perform(get("/").param("state", "BOGUS")
                        .with(user(principal("SUBMITTER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("未知任务状态")))
                .andExpect(content().string(containsString("暂无任务")));

        verify(taskService, never()).list(any(), any());
    }

    @Test
    void approverSeesPendingApprovalsWithDetailEntry() throws Exception {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("approvalId", "apr_1");
        item.put("taskId", "task_appr");
        item.put("projectId", "project_001");
        item.put("tool", "write_result");
        item.put("level", "T3");
        item.put("reason", "需要人工确认");
        item.put("requestedAt", "2026-12-05T10:00:00Z");
        item.put("waitingMinutes", 8L);
        when(approvals.list(any(), any()))
                .thenReturn(Map.of("items", List.of(item), "hasMore", true, "nextCursor", "cursor-1"));

        mvc.perform(get("/workbench/approvals")
                        .with(user(principal("APPROVER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("task_appr")))
                .andExpect(content().string(containsString("进入审批")))
                .andExpect(content().string(containsString("cursor=cursor-1")))
                .andExpect(content().string(containsString("name=\"_csrf\"")))
                .andExpect(content().string(not(containsString("<script>"))));
    }

    @Test
    void submitterCannotOpenApprovals() throws Exception {
        mvc.perform(get("/workbench/approvals")
                        .with(user(principal("SUBMITTER", "project_001"))))
                .andExpect(status().isForbidden())
                .andExpect(content().string(containsString("无权限")));

        verify(approvals, never()).list(any(), any());
    }

    @Test
    void approvalsShowGatewayDegradedNotice() throws Exception {
        when(approvals.list(any(), any())).thenThrow(new RestClientException("connection refused"));

        mvc.perform(get("/workbench/approvals")
                        .with(user(principal("APPROVER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("网关暂不可用")))
                .andExpect(content().string(containsString("暂无待审批项")));
    }

    @Test
    void adminSeesAuditWithFiltersKeptInPager() throws Exception {
        AuditEntry entry = new AuditEntry(
                "aud_1", "alice", "USER", "TASK_CREATED", "task_1",
                Map.of("taskId", "task_1"), Instant.parse("2026-12-05T08:00:00Z"));
        when(persistence.queryAudit(any()))
                .thenReturn(new AuditPage(List.of(entry), 1, 20, 21));

        mvc.perform(get("/workbench/audit")
                        .param("actor", "alice")
                        .param("action", "TASK_CREATED")
                        .param("from", "2026-12-01")
                        .with(user(principal("ADMIN", null))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("TASK_CREATED")))
                .andExpect(content().string(containsString("task_1")))
                .andExpect(content().string(containsString("actor=alice")))
                .andExpect(content().string(containsString("action=TASK_CREATED")))
                .andExpect(content().string(containsString("from=2026-12-01")))
                .andExpect(content().string(containsString("page=2")))
                .andExpect(content().string(containsString("name=\"_csrf\"")))
                .andExpect(content().string(containsString("src=\"/ask-widget.js\"")))
                .andExpect(content().string(not(containsString("\"><script"))));
    }

    @Test
    void orgSettingsRenderCollapsibleTreeAndSearch() throws Exception {
        com.inloe.poc.org.Org root = new com.inloe.poc.org.Org(
                "org_root", "tenant_001", null, "ROOT", "集团总部", "/org_root/", 1, 0, "ACTIVE", null);
        com.inloe.poc.org.Org child = new com.inloe.poc.org.Org(
                "org_a", "tenant_001", "org_root", "A001", "盾石信息", "/org_root/org_a/", 2, 10, "ACTIVE", null);
        when(orgRepository.list("tenant_001")).thenReturn(List.of(root, child));

        mvc.perform(get("/workbench/settings/orgs")
                        .with(user(principal("ADMIN", null))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("data-org-tree")))
                .andExpect(content().string(containsString("id=\"org-tree-search\"")))
                .andExpect(content().string(containsString("id=\"org-collapse-all\"")))
                .andExpect(content().string(containsString("data-org-toggle=\"org_root\"")))
                .andExpect(content().string(containsString("data-org-parent=\"org_root\"")))
                .andExpect(content().string(containsString("data-org-filter=\"orgParent\"")))
                .andExpect(content().string(containsString("src=\"/workbench-org.js\"")))
                .andExpect(content().string(not(containsString("<script>"))));
    }

    @Test
    void userSettingsShowGrantChipsAndSearchableEditor() throws Exception {
        com.inloe.poc.org.Org root = new com.inloe.poc.org.Org(
                "org_root", "tenant_001", null, "ROOT", "集团总部", "/org_root/", 1, 0, "ACTIVE", null);
        com.inloe.poc.org.Org child = new com.inloe.poc.org.Org(
                "org_a", "tenant_001", "org_root", "A001", "盾石信息", "/org_root/org_a/", 2, 10, "ACTIVE", null);
        when(orgRepository.list("tenant_001")).thenReturn(List.of(root, child));
        when(userAdminService.list("tenant_001")).thenReturn(List.of(
                new com.inloe.poc.org.UserAdminService.UserView(
                        "usr_1", "alice", "爱丽丝", "SUBMITTER", "org_a", "盾石信息",
                        null, "ACTIVE", null, List.of("org_root"))));

        mvc.perform(get("/workbench/settings/users").param("edit", "usr_1")
                        .with(user(principal("ADMIN", null))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("id=\"grantChips\"")))
                .andExpect(content().string(containsString("id=\"grantSearch\"")))
                .andExpect(content().string(containsString("data-org-id=\"org_root\"")))
                .andExpect(content().string(containsString("name=\"grants\" value=\"org_root\"")))
                .andExpect(content().string(containsString("data-code=\"A001\"")))
                .andExpect(content().string(containsString("src=\"/workbench-org.js\"")))
                .andExpect(content().string(not(containsString("name=\"grants\" multiple"))))
                .andExpect(content().string(not(containsString("<script>"))));
    }

    @Test
    void nonAdminCannotOpenAudit() throws Exception {
        mvc.perform(get("/workbench/audit")
                        .with(user(principal("APPROVER", "project_001"))))
                .andExpect(status().isForbidden())
                .andExpect(content().string(containsString("仅管理员")));

        verify(persistence, never()).queryAudit(any());
    }

    @Test
    void detailShowsDegradedAndApprovalsUnavailableWithoutErrorPage() throws Exception {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("state", "RUNNING");
        snapshot.put("taskType", "BID_DOCUMENT_ANALYSIS");
        snapshot.put("degraded", true);
        snapshot.put("degradedReason", "GATEWAY_UNREACHABLE");
        snapshot.put("approvalsAvailable", false);
        snapshot.put("approvals", List.of());
        when(taskService.get(eq("task_1"), any())).thenReturn(snapshot);
        when(persistence.findTaskAccess("task_1"))
                .thenReturn(Optional.of(new TaskAccess("tenant_001", "project_001", "usr_test")));

        mvc.perform(get("/workbench/tasks/task_1")
                        .with(user(principal("SUBMITTER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("网关不可达")))
                .andExpect(content().string(containsString("待审批明细暂不可查")))
                .andExpect(content().string(not(containsString("任务详情加载失败"))));
    }

    @Test
    void detailRendersStructuredTenderAnalysis() throws Exception {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schemaVersion", "tender-analysis/v1");
        result.put("status", "succeeded");
        result.put("summary", "资格条件 1 条，评分项 1 条，存在 1 项废标风险");
        result.put("promptVersion", "bid-review/v2");
        result.put("overview", Map.of(
                "projectName", "全民营销服务",
                "tenderer", "天津金隅津辰房地产开发有限公司",
                "controlPrice", "费率不超过 10.5%"));
        result.put("qualifications", List.of(Map.of(
                "category", "资质",
                "requirement", "具备独立法人资格，营业执照在有效期内",
                "mandatory", true,
                "disqualifying", true,
                "confidence", 0.9,
                "evidence", Map.of("section", "2.5.3.1", "quote", "任意一项不合格的投标文件，为无效投标"))));
        result.put("scoring", Map.of(
                "method", "综合评分法",
                "totalScore", 100,
                "priceWeight", 30,
                "items", List.of(Map.of(
                        "category", "技术标",
                        "item", "税源地",
                        "maxScore", 10,
                        "criteria", "能够为推介人在天津市当地缴纳个税",
                        "confidence", 0.8,
                        "evidence", Map.of("section", "2.5.3.3")))));
        result.put("risks", List.of(Map.of(
                "type", "废标",
                "description", "资格审查任一项不合格",
                "consequence", "投标无效")));
        result.put("clarifications", List.of(Map.of(
                "question", "付款节点是否可按季度结算",
                "reason", "原文仅指向合同附件")));

        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("state", "COMPLETED");
        snapshot.put("taskType", "BID_DOCUMENT_ANALYSIS");
        snapshot.put("approvals", List.of());
        snapshot.put("result", result);
        when(taskService.get(eq("task_analysis"), any())).thenReturn(snapshot);
        when(persistence.findTaskAccess("task_analysis"))
                .thenReturn(Optional.of(new TaskAccess("tenant_001", "project_001", "usr_test")));

        mvc.perform(get("/workbench/tasks/task_analysis")
                        .with(user(principal("SUBMITTER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("项目概况")))
                .andExpect(content().string(containsString("全民营销服务")))
                .andExpect(content().string(containsString("资格条件")))
                .andExpect(content().string(containsString("不满足即废标")))
                .andExpect(content().string(containsString("2.5.3.1")))
                .andExpect(content().string(containsString("评分办法与分值")))
                .andExpect(content().string(containsString("税源地")))
                .andExpect(content().string(containsString("废标与合规风险")))
                .andExpect(content().string(containsString("需澄清问题")))
                .andExpect(content().string(containsString("bid-review/v2")))
                .andExpect(content().string(not(containsString("\"schemaVersion\""))))
                .andExpect(content().string(containsString("/workbench-live.js")))
                .andExpect(content().string(containsString("data-task-id=\"task_analysis\"")))
                .andExpect(content().string(not(containsString("<script>"))));
    }

    @Test
    void detailRendersChecklistCoverageAndExportLink() throws Exception {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schemaVersion", "tender-analysis/v1.1");
        result.put("status", "succeeded");
        result.put("summary", "解析完成");
        result.put("taskId", "task_cov");
        Map<String, Object> checklist = new LinkedHashMap<>();
        checklist.put("profileId", "ann_group_v2");
        checklist.put("version", 1);
        checklist.put("total", 3);
        checklist.put("covered", 1);
        checklist.put("missed", 1);
        checklist.put("notApplicable", 0);
        checklist.put("unjudged", 1);
        checklist.put("coverageRate", 0.333);
        checklist.put("threshold", 0.9);
        checklist.put("needsManualReview", true);
        checklist.put("findings", List.of(
                Map.of("itemId", "ani_1", "group", "合规", "clause", "1.1",
                        "content", "投标保证金超过法定上限", "verdict", "hit",
                        "note", "原文明确 2%", "evidence", Map.of("section", "1.1", "quote", "2%")),
                Map.of("itemId", "ani_2", "group", "完整性", "clause", "2.3",
                        "content", "未列明质保金退还期限", "verdict", "miss",
                        "note", "原文未约定", "evidence", Map.of()),
                Map.of("itemId", "ani_3", "group", "风险性", "clause", "3.4",
                        "content", "关联投标未声明", "verdict", "unjudged",
                        "note", "", "evidence", Map.of())));
        result.put("checklist", checklist);
        result.put("risks", List.of(
                Map.of("type", "合规", "description", "清单外风险", "consequence", "警示"),
                Map.of("type", "合规", "description", "清单内风险", "consequence", "否决", "checklistItemId", "ani_2")));

        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("state", "COMPLETED");
        snapshot.put("taskType", "BID_DOCUMENT_ANALYSIS");
        snapshot.put("approvals", List.of());
        snapshot.put("result", result);
        when(taskService.get(eq("task_cov"), any())).thenReturn(snapshot);
        when(persistence.findTaskAccess("task_cov"))
                .thenReturn(Optional.of(new TaskAccess("tenant_001", "project_001", "usr_test")));

        mvc.perform(get("/workbench/tasks/task_cov")
                        .with(user(principal("SUBMITTER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("清单覆盖率")))
                .andExpect(content().string(containsString("覆盖 1 / 3（33.3%）")))
                .andExpect(content().string(containsString("清单外新增 1")))
                .andExpect(content().string(containsString("需人工复核")))
                .andExpect(content().string(containsString("未列明质保金退还期限")))
                .andExpect(content().string(containsString("关联投标未声明")))
                .andExpect(content().string(containsString("/api/tasks/task_cov/result/coverage.csv")))
                .andExpect(content().string(not(containsString("投标保证金超过法定上限"))));
    }

    @Test
    void detailRendersReadableEventsNewestFirst() throws Exception {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("state", "COMPLETED");
        snapshot.put("taskType", "BID_DOCUMENT_ANALYSIS");
        snapshot.put("approvals", List.of());
        snapshot.put("events", List.of(
                Map.of("seq", 1, "type", "TASK_STATE_CHANGED",
                        "payload", Map.of("to", "CREATED"), "at", "2026-12-06T04:08:02Z"),
                Map.of("seq", 2, "type", "TOOL_CALL_ENDED",
                        "payload", Map.of("toolName", "inloe_project_query", "ok", true, "durationMs", 14),
                        "at", "2026-12-06T04:08:04Z")));
        when(taskService.get(eq("task_events"), any())).thenReturn(snapshot);
        when(persistence.findTaskAccess("task_events"))
                .thenReturn(Optional.of(new TaskAccess("tenant_001", "project_001", "usr_test")));

        String html = mvc.perform(get("/workbench/tasks/task_events")
                        .with(user(principal("SUBMITTER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("id=\"events-body\"")))
                .andExpect(content().string(containsString("任务创建：已创建")))
                .andExpect(content().string(containsString("查询项目信息 &middot; 成功 &middot; 14ms")))
                .andExpect(content().string(containsString("#2 工具返回")))
                .andExpect(content().string(not(containsString("TASK_STATE_CHANGED"))))
                .andReturn().getResponse().getContentAsString();

        org.junit.jupiter.api.Assertions.assertTrue(html.indexOf(">#2<") < html.indexOf(">#1<"));
    }

    @Test
    void failedTaskShowsRetryButtonAndTerminalActivity() throws Exception {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("state", "FAILED");
        snapshot.put("taskType", "BID_DOCUMENT_ANALYSIS");
        snapshot.put("errorCode", "DSH_TURN_FAILED");
        snapshot.put("approvals", List.of());
        snapshot.put("events", List.of(Map.of("seq", 1, "type", "ERROR_RAISED",
                "payload", Map.of("code", "DSH_TURN_FAILED", "message", "服务暂不可用"),
                "at", "2026-12-06T04:08:02Z")));
        when(taskService.get(eq("task_failed"), any())).thenReturn(snapshot);
        when(persistence.findTaskAccess("task_failed"))
                .thenReturn(Optional.of(new TaskAccess("tenant_001", "project_001", "usr_test")));

        mvc.perform(get("/workbench/tasks/task_failed")
                        .with(user(principal("SUBMITTER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("重试任务")))
                .andExpect(content().string(containsString("/workbench/tasks/task_failed/retry")))
                .andExpect(content().string(containsString("id=\"live-activity\">&mdash;</dd>")));
    }

    @Test
    void runningTaskShowsCurrentActivityFromLastEvent() throws Exception {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("state", "RUNNING");
        snapshot.put("taskType", "BID_DOCUMENT_ANALYSIS");
        snapshot.put("toolCallCount", 1);
        snapshot.put("approvals", List.of());
        snapshot.put("events", List.of(Map.of("seq", 5, "type", "TOOL_CALL_STARTED",
                "payload", Map.of("toolName", "inloe_project_query", "toolLevel", "T1"),
                "at", "2026-12-06T04:08:04Z")));
        when(taskService.get(eq("task_running"), any())).thenReturn(snapshot);
        when(persistence.findTaskAccess("task_running"))
                .thenReturn(Optional.of(new TaskAccess("tenant_001", "project_001", "usr_test")));

        mvc.perform(get("/workbench/tasks/task_running")
                        .with(user(principal("SUBMITTER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(
                        "id=\"live-activity\">调用工具 &middot; 查询项目信息（T1）</dd>")));
    }

    @Test
    void retryRedirectsToClonedTask() throws Exception {
        when(taskService.retry(eq("task_failed"), any())).thenReturn(Map.of("taskId", "task_retry_1"));

        mvc.perform(post("/workbench/tasks/task_failed/retry")
                        .with(user(principal("SUBMITTER", "project_001")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/workbench/tasks/task_retry_1"));

        verify(taskService).retry(eq("task_failed"), any());
    }

    @Test
    void streamStartsSseAfterAccessCheck() throws Exception {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("state", "RUNNING");
        snapshot.put("taskType", "BID_DOCUMENT_ANALYSIS");
        when(taskService.get(eq("task_live"), any())).thenReturn(snapshot);

        mvc.perform(get("/workbench/tasks/task_live/stream")
                        .with(user(principal("SUBMITTER", "project_001"))))
                .andExpect(request().asyncStarted());

        verify(taskService).get(eq("task_live"), any());
        verify(liveHub).register(eq("task_live"), any());
        verify(liveHub).publish("task_live");
    }

    @Test
    void flowTemplateAdminPageRendersCanvasAndTemplateList() throws Exception {
        when(bidEvalFlowService.listTemplates(any())).thenReturn(Map.of(
                "templates", List.of(
                        flowTemplateView("default", "BBMG 标准五阶段（默认）", true, true),
                        flowTemplateView("tpl_custom1", "精简评标模板", false, false)),
                "total", 2));
        when(bidEvalFlowService.getTemplate(any(), eq("default")))
                .thenReturn(flowTemplateView("default", "BBMG 标准五阶段（默认）", true, true));

        mvc.perform(get("/workbench/settings/flow-templates")
                        .with(user(principal("ADMIN", null))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("流程模板画布")))
                .andExpect(content().string(containsString("id=\"flow-template-canvas\"")))
                .andExpect(content().string(containsString("action=\"/workbench/settings/flow-templates\"")))
                .andExpect(content().string(containsString("人工确认评分表")))
                .andExpect(content().string(containsString("锁定")))
                .andExpect(content().string(containsString("保存为自定义模板")))
                .andExpect(content().string(containsString("模板清单")))
                .andExpect(content().string(containsString("精简评标模板")))
                .andExpect(content().string(containsString("name=\"enabled_bbmg-bid-evidence-verify\"")))
                .andExpect(content().string(not(containsString("name=\"enabled_bbmg-bid-score-item\""))))
                .andExpect(content().string(containsString("value=\"BBMG 标准五阶段（默认）（副本）\"")))
                .andExpect(content().string(containsString("href=\"/workbench/settings/flow-templates\"")))
                .andExpect(content().string(not(containsString("<script>"))));
    }

    @Test
    void flowTemplateAdminPageSwitchesToCustomTemplate() throws Exception {
        when(bidEvalFlowService.listTemplates(any())).thenReturn(Map.of(
                "templates", List.of(
                        flowTemplateView("default", "BBMG 标准五阶段（默认）", true, true),
                        flowTemplateView("tpl_custom1", "精简评标模板", false, false)),
                "total", 2));
        when(bidEvalFlowService.getTemplate(any(), eq("tpl_custom1")))
                .thenReturn(flowTemplateView("tpl_custom1", "精简评标模板", false, false));

        mvc.perform(get("/workbench/settings/flow-templates").param("templateId", "tpl_custom1")
                        .with(user(principal("ADMIN", null))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("精简评标模板")))
                .andExpect(content().string(containsString("保存模板修改")))
                .andExpect(content().string(containsString("name=\"templateId\" value=\"tpl_custom1\"")))
                .andExpect(content().string(not(containsString("name=\"enabled_bbmg-bid-evidence-verify\" value=\"true\" checked"))));
    }

    @Test
    void nonAdminCannotOpenFlowTemplateAdminPage() throws Exception {
        mvc.perform(get("/workbench/settings/flow-templates")
                        .with(user(principal("SUBMITTER", "project_001"))))
                .andExpect(status().isForbidden())
                .andExpect(content().string(containsString("流程模板仅管理员可维护")));
        mvc.perform(get("/workbench/settings/flow-templates")
                        .with(user(principal("APPROVER", "project_001"))))
                .andExpect(status().isForbidden());
    }

    @Test
    void adminSavesFlowTemplateFromAdminPage() throws Exception {
        when(bidEvalFlowService.saveTemplate(any(), any())).thenReturn(Map.of(
                "templateId", "tpl_new1", "name", "精简模板", "builtIn", false));

        mvc.perform(post("/workbench/settings/flow-templates")
                        .param("name", "精简模板")
                        .param("description", "停用引文核验")
                        .param("maxItems", "8")
                        .param("enabled_bbmg-bid-rubric-extract", "true")
                        .param("timeout_bbmg-bid-page-ocr", "320")
                        .param("timeout_bbmg-bid-score-item", "60")
                        .param("timeout_bbmg-bid-evidence-verify", "90")
                        .with(user(principal("ADMIN", null)))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/workbench/settings/flow-templates?templateId=tpl_new1"));

        ArgumentCaptor<com.inloe.poc.bid.flow.BidEvalFlowDtos.SaveTemplateRequest> captor =
                ArgumentCaptor.forClass(com.inloe.poc.bid.flow.BidEvalFlowDtos.SaveTemplateRequest.class);
        verify(bidEvalFlowService).saveTemplate(any(), captor.capture());
        com.inloe.poc.bid.flow.BidEvalFlowDtos.SaveTemplateRequest req = captor.getValue();
        org.junit.jupiter.api.Assertions.assertEquals(null, req.templateId());
        org.junit.jupiter.api.Assertions.assertEquals("精简模板", req.name());
        org.junit.jupiter.api.Assertions.assertEquals(8, req.maxItems());
        org.junit.jupiter.api.Assertions.assertEquals(9, req.steps().size());
        Map<String, com.inloe.poc.bid.flow.BidEvalFlowDtos.StepInput> byProfile = new LinkedHashMap<>();
        for (com.inloe.poc.bid.flow.BidEvalFlowDtos.StepInput step : req.steps()) {
            byProfile.put(step.agentProfile(), step);
        }
        org.junit.jupiter.api.Assertions.assertTrue(byProfile.get("bbmg-bid-rubric-extract").enabled());
        org.junit.jupiter.api.Assertions.assertFalse(byProfile.get("bbmg-bid-evidence-verify").enabled());
        org.junit.jupiter.api.Assertions.assertTrue(byProfile.get("bbmg-bid-score-item").enabled());
        org.junit.jupiter.api.Assertions.assertEquals(320, byProfile.get("bbmg-bid-page-ocr").timeoutSeconds());
        org.junit.jupiter.api.Assertions.assertEquals(60, byProfile.get("bbmg-bid-score-item").timeoutSeconds());
    }

    @Test
    void nonAdminCannotSaveFlowTemplate() throws Exception {
        mvc.perform(post("/workbench/settings/flow-templates")
                        .param("name", "非法模板")
                        .param("templateId", "tpl_custom1")
                        .with(user(principal("SUBMITTER", "project_001")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/workbench/settings/flow-templates?templateId=tpl_custom1"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash()
                        .attribute("error", "流程模板仅管理员可维护。"));
        verify(bidEvalFlowService, never()).saveTemplate(any(), any());
    }

    @Test
    void adminSaveFlowTemplateValidatesNumbers() throws Exception {
        mvc.perform(post("/workbench/settings/flow-templates")
                        .param("name", "非法模板")
                        .param("maxItems", "abc")
                        .with(user(principal("ADMIN", null)))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/workbench/settings/flow-templates"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash()
                        .attribute("error", "评分项上限须为 1-30 的整数"));

        mvc.perform(post("/workbench/settings/flow-templates")
                        .param("name", "非法模板")
                        .param("maxItems", "8")
                        .param("timeout_bbmg-bid-page-ocr", "abc")
                        .with(user(principal("ADMIN", null)))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash()
                        .attribute("error", "「标书页面文字识别」单步超时须为 5-1800 的整数"));
        verify(bidEvalFlowService, never()).saveTemplate(any(), any());
    }

    private static Map<String, Object> flowTemplateView(
            String id, String name, boolean builtIn, boolean evidenceEnabled) {
        List<Map<String, Object>> steps = new ArrayList<>();
        for (Map<String, Object> emp : com.inloe.poc.bid.flow.BidEvalFlowDefinition.employeeDefinitions()) {
            String profile = String.valueOf(emp.get("agentProfile"));
            Map<String, Object> step = new LinkedHashMap<>();
            step.put("agentProfile", profile);
            step.put("label", emp.get("label"));
            step.put("stage", emp.get("stage"));
            step.put("stageLabel", emp.get("stageLabel"));
            step.put("required", emp.get("required"));
            step.put("fallback", emp.get("fallback"));
            step.put("enabled", Boolean.TRUE.equals(emp.get("required"))
                    || !"bbmg-bid-evidence-verify".equals(profile) || evidenceEnabled);
            step.put("timeoutSeconds", 300);
            step.put("timeoutMin", 5);
            step.put("timeoutMax", 1800);
            steps.add(step);
        }
        Map<String, Object> gate = new LinkedHashMap<>();
        gate.put("stage", "tender");
        gate.put("key", "rubric");
        gate.put("label", "人工确认评分表");
        gate.put("status", "AWAITING_RUBRIC");
        gate.put("locked", true);
        gate.put("note", "合规关卡不可关闭");
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("templateId", id);
        view.put("name", name);
        view.put("description", builtIn ? "默认模板" : "自定义说明");
        view.put("builtIn", builtIn);
        view.put("maxItems", 10);
        view.put("humanGate", gate);
        view.put("steps", steps);
        view.put("updatedByName", builtIn ? null : "管理员");
        view.put("updatedAt", builtIn ? null : "2026-12-19 13:00:00");
        return view;
    }

    @Test
    void boardRendersGeneralTaskDomainWithoutProcurementProject() throws Exception {
        TaskSummary general = new TaskSummary(
                "task_hr", "general", "sol-hr-employee-service-assistant",
                "sol-hr-employee-service-assistant", "COMPLETED", "2026-12-19 10:00:00", null,
                false, true, "2026-12-19 09:50", "tester");
        when(taskService.list(any(), any()))
                .thenReturn(new TaskPage(List.of(general), 1, 10, 1, false));

        mvc.perform(get("/")
                        .with(user(principal("SUBMITTER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("项目 / 任务域")))
                .andExpect(content().string(containsString("通用任务")))
                .andExpect(content().string(containsString("HR 员工服务与人才数据助手")))
                .andExpect(content().string(not(containsString(">general<"))));
    }

    @Test
    void detailRendersGeneralSolutionEnvelopeWithoutProcurementProject() throws Exception {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("summary", "年假按累计工作年限计算。");
        data.put("decision", "按知识库口径答复并提示数据边界。");
        data.put("next_steps", List.of("核对入职年限", "查询年假余额"));
        data.put("risk_notes", List.of("不替代 HR 系统正式数据。"));
        data.put("citations", List.of("员工假期制度"));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", "ok");
        result.put("data", data);
        result.put("issues", List.of());

        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("state", "COMPLETED");
        snapshot.put("taskType", "sol-hr-employee-service-assistant");
        snapshot.put("agentProfile", "sol-hr-employee-service-assistant");
        snapshot.put("projectId", "general");
        snapshot.put("approvals", List.of());
        snapshot.put("result", result);
        when(taskService.get(eq("task_hr_detail"), any())).thenReturn(snapshot);
        when(persistence.findTaskAccess("task_hr_detail"))
                .thenReturn(Optional.of(new TaskAccess("tenant_001", "general", "usr_test")));

        mvc.perform(get("/workbench/tasks/task_hr_detail")
                        .with(user(principal("SUBMITTER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("通用任务（不绑定招采项目）")))
                .andExpect(content().string(containsString("任务域")))
                .andExpect(content().string(containsString("HR 员工服务与人才数据助手")))
                .andExpect(content().string(containsString("结构化结果信封")))
                .andExpect(content().string(containsString("正常完成")))
                .andExpect(content().string(containsString("年假按累计工作年限计算")))
                .andExpect(content().string(containsString("建议结论")))
                .andExpect(content().string(containsString("下一步")))
                .andExpect(content().string(containsString("核对入职年限")))
                .andExpect(content().string(containsString("风险提示")))
                .andExpect(content().string(containsString("引用来源")))
                .andExpect(content().string(containsString("data-result-ready=\"true\"")))
                .andExpect(content().string(not(containsString("项目 general"))));
    }

    @Test
    void analystSidebarShowsOrganizationWhileOtherRolesKeepProject() throws Exception {
        when(taskService.list(any(), any()))
                .thenReturn(new TaskPage(List.of(), 1, 10, 0, false));
        PilotUserPrincipal analyst = new PilotUserPrincipal(
                "usr_analyst", "analyst1", "hash", "测试分析员", "tenant_001", null, "ANALYST", true,
                (Instant) null, "org_root", "集团总部", null);
        mvc.perform(get("/")
                        .with(user(analyst)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("所属组织")))
                .andExpect(content().string(containsString("集团总部")))
                .andExpect(content().string(not(containsString("当前项目"))));

        mvc.perform(get("/")
                        .with(user(principal("SUBMITTER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("当前项目")))
                .andExpect(content().string(containsString("project_001")))
                .andExpect(content().string(not(containsString("所属组织"))));
    }

    @Test
    void adminSeesRenamedAssistantEntryAndPageContext() throws Exception {
        when(taskService.list(any(), any()))
                .thenReturn(new TaskPage(List.of(), 1, 10, 0, false));

        mvc.perform(get("/")
                        .with(user(principal("ADMIN", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("aria-label=\"打开智能助手\"")))
                .andExpect(content().string(containsString("INLOE 智能助手")))
                .andExpect(content().string(containsString("data-page=\"tasks\"")))
                .andExpect(content().string(not(containsString(">问数</button>"))));
    }

    @Test
    void taskBoardListsParsedProjectFilesInsteadOfUploadInput() throws Exception {
        when(taskService.list(any(), any()))
                .thenReturn(new TaskPage(List.of(), 1, 10, 0, false));
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("documentId", "doc_parsed_1");
        doc.put("projectId", "project_001");
        doc.put("projectName", "金隅试点项目");
        doc.put("filename", "招标文件.pdf");
        doc.put("kind", "tender");
        doc.put("subject", null);
        doc.put("version", "V1.0");
        when(bidDocumentRepository.listParsedForAnalysis("tenant_001", "project_001", 200))
                .thenReturn(List.of(doc));

        mvc.perform(get("/workbench/tasks")
                        .param("documentId", "doc_parsed_1")
                        .with(user(principal("SUBMITTER", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("name=\"documentId\"")))
                .andExpect(content().string(containsString("招标文件.pdf")))
                .andExpect(content().string(containsString("value=\"doc_parsed_1\" selected")))
                .andExpect(content().string(not(containsString("type=\"file\""))));

        verify(bidDocumentRepository).listParsedForAnalysis("tenant_001", "project_001", 200);
    }

    @Test
    void taskBoardAdminWithProjectFilterScopesDocsSidebarAndLinks() throws Exception {
        when(taskService.list(any(), any()))
                .thenReturn(new TaskPage(List.of(), 1, 10, 0, false));
        when(bidProjectRepository.findName("tenant_001", "prj_new")).thenReturn(Optional.of("新项目"));
        when(bidDocumentRepository.listParsedForAnalysis("tenant_001", "prj_new", 200))
                .thenReturn(List.of());

        mvc.perform(get("/workbench/tasks")
                        .param("projectId", "prj_new")
                        .with(user(principal("ADMIN", "project_001"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("新项目（prj_new）")))
                .andExpect(content().string(containsString("href=\"/workbench/bid?projectId=prj_new\"")))
                .andExpect(content().string(containsString("href=\"/workbench/tasks?projectId=prj_new#submit\"")))
                .andExpect(content().string(containsString("href=\"/workbench/bid/documents?projectId=prj_new\"")))
                .andExpect(content().string(not(containsString("<script>"))));

        ArgumentCaptor<TaskListRequest> captor = ArgumentCaptor.forClass(TaskListRequest.class);
        verify(taskService).list(captor.capture(), any());
        org.junit.jupiter.api.Assertions.assertEquals("prj_new", captor.getValue().projectId());
        verify(bidDocumentRepository).listParsedForAnalysis("tenant_001", "prj_new", 200);
    }

    @Test
    void taskBoardCreatesAnalysisFromExistingParsedDocument() throws Exception {
        com.inloe.poc.bid.BidDocumentView doc = new com.inloe.poc.bid.BidDocumentView(
                "doc_parsed_1", "tenant_001", "project_001", "招标文件.pdf", "tender", null, "V1.0",
                "application/pdf", 1024L, "hash", "tenant_001/project_001/incoming/doc_parsed_1.pdf",
                "READY", "PARSED", 3, null, java.time.LocalDateTime.of(2026, 12, 22, 10, 0));
        when(bidDocumentRepository.findInTenant("tenant_001", "doc_parsed_1")).thenReturn(Optional.of(doc));
        when(taskService.create(any(), any())).thenReturn(Map.of("taskId", "task_new_1"));

        mvc.perform(post("/workbench/tasks")
                        .param("documentId", "doc_parsed_1")
                        .param("requirements", "重点识别评分标准")
                        .param("approvalRequired", "on")
                        .with(user(principal("SUBMITTER", "project_001")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/workbench/tasks/task_new_1"));

        ArgumentCaptor<ApiDtos.CreateTaskRequest> captor = ArgumentCaptor.forClass(ApiDtos.CreateTaskRequest.class);
        verify(taskService).create(captor.capture(), any());
        ApiDtos.CreateTaskRequest request = captor.getValue();
        org.junit.jupiter.api.Assertions.assertEquals("tenant_001", request.tenantId());
        org.junit.jupiter.api.Assertions.assertEquals("project_001", request.projectId());
        org.junit.jupiter.api.Assertions.assertEquals("BID_DOCUMENT_ANALYSIS", request.taskType());
        org.junit.jupiter.api.Assertions.assertEquals("bid-analysis", request.agentProfile());
        org.junit.jupiter.api.Assertions.assertEquals(List.of("doc_parsed_1"), request.input().fileIds());
        org.junit.jupiter.api.Assertions.assertEquals("doc_parsed_1", request.input().documentId());
        org.junit.jupiter.api.Assertions.assertEquals("重点识别评分标准", request.input().requirements());
        org.junit.jupiter.api.Assertions.assertEquals(Boolean.TRUE, request.context().approvalRequired());
        verify(extractor, never()).extract(any());
        verify(taskService, never()).uploadFile(any(), any(), any());
    }

    @Test
    void taskBoardRejectsUnparsedDocumentAndApproverSubmission() throws Exception {
        com.inloe.poc.bid.BidDocumentView pending = new com.inloe.poc.bid.BidDocumentView(
                "doc_pending", "tenant_001", "project_001", "招标文件.pdf", "tender", null, "V1.0",
                "application/pdf", 1024L, "hash", "key", "READY", "STORED", 0, null,
                java.time.LocalDateTime.of(2026, 12, 22, 10, 0));
        when(bidDocumentRepository.findInTenant("tenant_001", "doc_pending")).thenReturn(Optional.of(pending));

        mvc.perform(post("/workbench/tasks")
                        .param("documentId", "doc_pending")
                        .with(user(principal("SUBMITTER", "project_001")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/workbench/tasks"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .flash().attribute("error", containsString("已解析")));

        mvc.perform(post("/workbench/tasks")
                        .param("documentId", "doc_pending")
                        .with(user(principal("APPROVER", "project_001")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/workbench/tasks"));

        verify(taskService, never()).create(any(), any());
    }

    private static TaskSummary summary(String taskId) {
        return new TaskSummary(
                taskId, "project_001", "BID_DOCUMENT_ANALYSIS", "bid-analysis",
                "COMPLETED", "2026-12-05 10:00:00", null, true, true,
                "2026-12-05 09:00", "tester");
    }

    private static PilotUserPrincipal principal(String role, String projectId) {
        return new PilotUserPrincipal(
                "usr_test", "tester", "hash", "测试用户", "tenant_001", projectId, role, true, (Instant) null);
    }
}
