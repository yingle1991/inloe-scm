package com.inloe.poc.web;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inloe.poc.auth.LogoutAuditHandler;
import com.inloe.poc.auth.PilotAuthProperties;
import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.auth.SecurityConfig;
import com.inloe.poc.bid.flow.BidEvalFlowDefinition;
import com.inloe.poc.bid.flow.BidEvalFlowException;
import com.inloe.poc.bid.flow.BidEvalFlowService;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = BidEvalFlowController.class)
@Import(SecurityConfig.class)
@EnableConfigurationProperties(PilotAuthProperties.class)
class BidEvalFlowControllerTest {

    @Autowired
    private MockMvc mvc;

    @MockBean
    private BidEvalFlowService flows;

    @MockBean
    private LogoutAuditHandler logoutAuditHandler;

    @Test
    void definitionExposesFiveStagesAndNineEmployees() throws Exception {
        when(flows.definition()).thenReturn(BidEvalFlowDefinition.definition());

        mvc.perform(get("/api/bid-eval-flows/definition").with(user(principal("SUBMITTER"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.contract").value("bbmg-dsh-workflow/v1"))
                .andExpect(jsonPath("$.stages.length()").value(5))
                .andExpect(jsonPath("$.stages[0].key").value("extract"))
                .andExpect(jsonPath("$.stages[4].key").value("report"))
                .andExpect(jsonPath("$.employees.length()").value(9))
                .andExpect(jsonPath("$.rubricGate").value(containsString("AWAITING_RUBRIC")));
    }

    @Test
    void requiresAuthentication() throws Exception {
        mvc.perform(get("/api/bid-eval-flows")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/bid-eval-flows").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"projectId\":\"project_001\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void listsFlows() throws Exception {
        when(flows.list(any(), eq("project_001"), eq(20))).thenReturn(Map.of(
                "flows", List.of(Map.of("flowId", "flw_1", "status", "RUNNING")), "total", 1));

        mvc.perform(get("/api/bid-eval-flows").param("projectId", "project_001").param("limit", "20")
                        .with(user(principal("ADMIN"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.flows[0].flowId").value("flw_1"));

        verify(flows).list(any(PilotUserPrincipal.class), eq("project_001"), eq(20));
    }

    @Test
    void createsFlowWith202() throws Exception {
        when(flows.create(any(), any())).thenReturn(Map.of("flowId", "flw_new", "status", "RUNNING"));

        mvc.perform(post("/api/bid-eval-flows").with(user(principal("SUBMITTER"))).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"projectId\":\"project_001\",\"name\":\"评标流程\",\"maxItems\":5}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.flowId").value("flw_new"));
    }

    @Test
    void rejectsInvalidCreateBodyWith400() throws Exception {
        mvc.perform(post("/api/bid-eval-flows").with(user(principal("SUBMITTER"))).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"projectId\":\"project_001\",\"maxItems\":99}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));

        mvc.perform(post("/api/bid-eval-flows").with(user(principal("SUBMITTER"))).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("not-json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));
    }

    @Test
    void mapsFlowBusinessErrors() throws Exception {
        when(flows.get(any(), eq("flw_missing")))
                .thenThrow(BidEvalFlowException.notFound("评标流程不存在：flw_missing"));
        when(flows.cancel(any(), eq("flw_done")))
                .thenThrow(BidEvalFlowException.conflict("FLOW_NOT_CANCELLABLE", "流程已结束，不能取消"));
        when(flows.create(any(), any()))
                .thenThrow(BidEvalFlowException.stepFailed("FLOW_STEP_FAILED", "数字员工执行失败"));

        mvc.perform(get("/api/bid-eval-flows/flw_missing").with(user(principal("SUBMITTER"))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("FLOW_NOT_FOUND"));

        mvc.perform(post("/api/bid-eval-flows/flw_done/cancel").with(user(principal("ADMIN"))).with(csrf()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("FLOW_NOT_CANCELLABLE"));

        mvc.perform(post("/api/bid-eval-flows").with(user(principal("SUBMITTER"))).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"projectId\":\"project_001\"}"))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.error.code").value("FLOW_STEP_FAILED"));
    }

    @Test
    void mapsAccessDeniedTo403() throws Exception {
        when(flows.list(any(), eq("project_002"), eq(50)))
                .thenThrow(new AccessDeniedException("无权访问其他组织的项目"));

        mvc.perform(get("/api/bid-eval-flows").param("projectId", "project_002")
                        .with(user(principal("APPROVER"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"))
                .andExpect(jsonPath("$.error.message").value("无权访问其他组织的项目"));
    }

    @Test
    void confirmsRubricAndCancels() throws Exception {
        when(flows.confirmRubric(any(), eq("flw_1"), any())).thenReturn(Map.of("flowId", "flw_1", "status", "RUNNING"));
        when(flows.cancel(any(), eq("flw_1"))).thenReturn(Map.of("flowId", "flw_1", "status", "CANCELLED"));

        mvc.perform(post("/api/bid-eval-flows/flw_1/rubric/confirm")
                        .with(user(principal("APPROVER"))).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"items\":[{\"itemId\":\"R01\",\"name\":\"技术方案\",\"maxScore\":10}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RUNNING"));

        mvc.perform(post("/api/bid-eval-flows/flw_1/rubric/confirm")
                        .with(user(principal("APPROVER"))).with(csrf()))
                .andExpect(status().isOk());

        mvc.perform(post("/api/bid-eval-flows/flw_1/cancel")
                        .with(user(principal("ADMIN"))).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));
    }

    @Test
    void reportSupportsJsonAndEscapedHtml() throws Exception {
        when(flows.report(any(), eq("flw_1"))).thenReturn(reportFixture());

        mvc.perform(get("/api/bid-eval-flows/flw_1/report").with(user(principal("APPROVER"))))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.flowId").value("flw_1"))
                .andExpect(jsonPath("$.bidders[0].aiScore").value(8.5));

        mvc.perform(get("/api/bid-eval-flows/flw_1/report").param("format", "html")
                        .with(user(principal("APPROVER"))))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.parseMediaType("text/html;charset=UTF-8")))
                .andExpect(content().string(containsString("评标报告")))
                .andExpect(content().string(containsString("&lt;script&gt;alert(1)&lt;/script&gt;")))
                .andExpect(content().string(not(containsString("<script>alert(1)</script>"))))
                .andExpect(content().string(containsString("评分项矩阵")));
    }

    @Test
    void listsAndGetsTemplates() throws Exception {
        when(flows.listTemplates(any())).thenReturn(Map.of(
                "templates", List.of(Map.of("templateId", "default", "name", "BBMG 标准五阶段（默认）", "builtIn", true)),
                "total", 1));
        when(flows.getTemplate(any(), eq("default"))).thenReturn(Map.of(
                "templateId", "default", "name", "BBMG 标准五阶段（默认）", "builtIn", true,
                "maxItems", 10, "steps", List.of(), "humanGate", Map.of("locked", true)));

        mvc.perform(get("/api/bid-eval-flows/templates").with(user(principal("APPROVER"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.templates[0].templateId").value("default"));

        mvc.perform(get("/api/bid-eval-flows/templates/default").with(user(principal("SUBMITTER"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.builtIn").value(true))
                .andExpect(jsonPath("$.humanGate.locked").value(true));
    }

    @Test
    void savesTemplateAndMapsTemplateErrors() throws Exception {
        when(flows.saveTemplate(any(), any())).thenReturn(Map.of(
                "templateId", "tpl_0123456789abcdefghijkl", "name", "精简模板", "builtIn", false));

        mvc.perform(post("/api/bid-eval-flows/templates")
                        .with(user(principal("SUBMITTER"))).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"精简模板\",\"description\":\"停用部分员工\",\"maxItems\":8,"
                                + "\"steps\":[{\"agentProfile\":\"bbmg-bid-evidence-verify\","
                                + "\"enabled\":false,\"timeoutSeconds\":60}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.templateId").value("tpl_0123456789abcdefghijkl"));

        mvc.perform(post("/api/bid-eval-flows/templates")
                        .with(user(principal("SUBMITTER"))).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));

        when(flows.saveTemplate(any(), any()))
                .thenThrow(BidEvalFlowException.badRequest("FLOW_REQUIRED_STEP", "核心数字员工不可停用"));
        mvc.perform(post("/api/bid-eval-flows/templates")
                        .with(user(principal("SUBMITTER"))).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"非法模板\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("FLOW_REQUIRED_STEP"));

        when(flows.getTemplate(any(), eq("tpl_missing")))
                .thenThrow(BidEvalFlowException.templateNotFound("流程模板不存在：tpl_missing"));
        mvc.perform(get("/api/bid-eval-flows/templates/tpl_missing").with(user(principal("ADMIN"))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("FLOW_TEMPLATE_NOT_FOUND"));
    }

    @Test
    void templatesRequireAuthentication() throws Exception {
        mvc.perform(get("/api/bid-eval-flows/templates")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/bid-eval-flows/templates").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"x\"}"))
                .andExpect(status().isUnauthorized());
    }

    private static Map<String, Object> reportFixture() {
        Map<String, Object> rubric = new java.util.LinkedHashMap<>();
        rubric.put("source", "confirmed");
        rubric.put("confirmedByName", "测试审批人");
        rubric.put("confirmedAt", "2026-12-19T10:10:00Z");
        rubric.put("totalMaxScore", 10.0);
        rubric.put("items", List.of(Map.of("itemId", "R01", "name", "技术方案", "maxScore", 10.0)));
        rubric.put("gateClauses", List.of(Map.of("clauseId", "G01", "text", "独立法人")));

        Map<String, Object> bidder = new java.util.LinkedHashMap<>();
        bidder.put("rank", 1);
        bidder.put("subject", "<script>alert(1)</script>");
        bidder.put("kind", "技术标");
        bidder.put("gateStatus", "pass");
        bidder.put("gateStatusLabel", "通过");
        bidder.put("aiScore", 8.5);
        bidder.put("maxScore", 10.0);
        bidder.put("itemCount", 1);
        bidder.put("needsReviewCount", 0);
        bidder.put("verdictCounts", Map.of("met", 1));

        Map<String, Object> cell = new java.util.LinkedHashMap<>();
        cell.put("verdict", "met");
        cell.put("verdictLabel", "满足");
        cell.put("suggestedScore", 8.5);
        cell.put("needsReview", false);
        cell.put("reason", "证据充分");
        cell.put("evidenceBlockIds", List.of("blk_1"));
        Map<String, Object> row = new java.util.LinkedHashMap<>();
        row.put("itemId", "R01");
        row.put("name", "技术方案");
        row.put("maxScore", 10.0);
        row.put("results", Map.of("<script>alert(1)</script>", cell));

        Map<String, Object> report = new java.util.LinkedHashMap<>();
        report.put("flowId", "flw_1");
        report.put("flowName", "标书评标流程");
        report.put("projectId", "project_001");
        report.put("projectName", "金隅试点项目");
        report.put("generatedAt", "2026-12-19T10:30:00Z");
        report.put("method", "bbmg 五阶段数字员工编排");
        report.put("disclaimer", "AI 结果仅供参考");
        report.put("rubric", rubric);
        report.put("bidders", List.of(bidder));
        report.put("matrix", List.of(row));
        report.put("gateMatrix", List.of());
        report.put("pendingReview", List.of());
        return report;
    }

    private static PilotUserPrincipal principal(String role) {
        return new PilotUserPrincipal("user_001", role.toLowerCase() + "_user", "hash",
                "测试" + role, "tenant_001", "project_001", role, true, (Instant) null);
    }
}
