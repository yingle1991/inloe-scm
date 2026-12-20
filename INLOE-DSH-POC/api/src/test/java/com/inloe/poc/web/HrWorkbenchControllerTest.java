package com.inloe.poc.web;

import static org.assertj.core.api.Assertions.assertThat;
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
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inloe.poc.auth.LogoutAuditHandler;
import com.inloe.poc.auth.PilotAuthProperties;
import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.auth.SecurityConfig;
import com.inloe.poc.bid.tools.BidToolException;
import com.inloe.poc.hr.HrOntologyResolveTool;
import com.inloe.poc.hr.HrTalentProfileTool;
import com.inloe.poc.hr.HrTalentRecommendTool;
import com.inloe.poc.hr.HrTalentReserveTool;
import com.inloe.poc.persistence.TaskPersistence;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 人资工作台：按角色访问控制、三场景流程调用、参数校验、上游错误映射、Markdown 安全渲染与审计脱敏。
 */
@WebMvcTest(controllers = HrWorkbenchController.class)
@Import(SecurityConfig.class)
@EnableConfigurationProperties(PilotAuthProperties.class)
class HrWorkbenchControllerTest {

    @Autowired
    private MockMvc mvc;

    @MockBean
    private LogoutAuditHandler logoutAuditHandler;

    @MockBean
    private TaskPersistence persistence;

    @MockBean
    private HrOntologyResolveTool ontologyTool;

    @MockBean
    private HrTalentProfileTool profileTool;

    @MockBean
    private HrTalentRecommendTool recommendTool;

    @MockBean
    private HrTalentReserveTool reserveTool;

    private static PilotUserPrincipal principal(String role) {
        return new PilotUserPrincipal("user_001", role.toLowerCase() + "_user", "hash",
                "测试" + role, "tenant_001", "project_001", role, true, null);
    }

    private static Map<String, Object> ontology() {
        Map<String, Object> mapping = new LinkedHashMap<>();
        mapping.put("table", "PS_DC_INT_AI_JOB_Z");
        mapping.put("column", "HR_STATUS");
        mapping.put("semantic_filter", "HR_STATUS='A' 在职");
        Map<String, Object> constraint = new LinkedHashMap<>();
        constraint.put("severity", "block");
        constraint.put("description", "“在职”口径固定为 HR_STATUS='A'，一人可多任期");
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("query", "在职");
        entry.put("status", "resolved");
        entry.put("coverage_status", "supported");
        entry.put("term", Map.of("name", "在职", "definition", "员工当前在职状态口径", "scope", "员工任职"));
        entry.put("mappings", List.of(mapping));
        entry.put("constraints", List.of(constraint));
        entry.put("relations", List.of());
        entry.put("evidence", List.of(Map.of("id", "ev_1")));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", "ok");
        result.put("version", "ontology_v1");
        result.put("processed_count", 2);
        result.put("results", List.of(entry));
        return result;
    }

    private static Map<String, Object> markdown(String content) {
        return Map.of("ok", true, "format", "markdown", "content", content, "truncated", false, "exitCode", 0);
    }

    @Test
    void analystAndAdminCanOpenWorkbenchWhileOtherRolesAreForbidden() throws Exception {
        for (String role : List.of("SUBMITTER", "APPROVER", "SUPPLIER")) {
            mvc.perform(get("/workbench/hr").with(user(principal(role))))
                    .andExpect(status().isForbidden())
                    .andExpect(content().string(containsString("无权访问人资工作台")))
                    .andExpect(content().string(not(containsString("id=\"hr-query-form\""))))
                    .andExpect(content().string(not(containsString("href=\"/workbench/hr\""))));
        }

        mvc.perform(get("/workbench/hr").with(user(principal("ANALYST"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("人资工作台 · 人才洞察")))
                .andExpect(content().string(containsString("href=\"/workbench/hr\"")))
                .andExpect(content().string(containsString("人才画像")))
                .andExpect(content().string(containsString("岗位人才推荐")))
                .andExpect(content().string(containsString("岗位人才储备")))
                .andExpect(content().string(containsString("aria-label=\"人才洞察流程\"")))
                .andExpect(content().string(containsString("data-hr-flow")))
                .andExpect(content().string(containsString("name=\"_csrf\"")))
                .andExpect(content().string(containsString("src=\"/workbench-hr.js\"")))
                .andExpect(content().string(not(containsString("<script>"))))
                .andExpect(content().string(containsString("sol-hr-employee-service-assistant")));

        mvc.perform(get("/workbench/hr").param("scene", "recommend").param("keyword", "财务核算专员")
                        .with(user(principal("ADMIN"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("岗位人才推荐查询")))
                .andExpect(content().string(containsString("value=\"财务核算专员\"")))
                .andExpect(content().string(containsString("name=\"pool\"")));
    }

    @Test
    void submitterCannotRunWorkbenchFlow() throws Exception {
        mvc.perform(post("/workbench/hr/run")
                        .param("scene", "profile")
                        .param("key", "10801120")
                        .with(user(principal("SUBMITTER")))
                        .with(csrf()))
                .andExpect(status().isForbidden())
                .andExpect(content().string(containsString("无权访问人资工作台")));

        verify(ontologyTool, never()).execute(any(), any());
        verify(profileTool, never()).execute(any(), any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void profileRunCallsOntologyAndProfileAndAuditsWithoutPlaintext() throws Exception {
        when(ontologyTool.execute(any(), any())).thenReturn(ontology());
        when(profileTool.execute(any(), any())).thenReturn(markdown("""
                # **张三** · 人才画像
                ## 基本信息
                - 工号：10801120
                | 项目 | 值 |
                | --- | --- |
                | 职业三度 | H/B/D |
                <script>alert(1)</script>
                """));

        mvc.perform(post("/workbench/hr/run")
                        .param("scene", "profile")
                        .param("key", "10801120")
                        .param("kind", "tech")
                        .with(user(principal("ANALYST")))
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("人才画像洞察结果")))
                .andExpect(content().string(containsString("data-result-ready=\"true\"")))
                .andExpect(content().string(containsString("inloe_hr_talent_profile")))
                .andExpect(content().string(containsString("ontology_v1")))
                .andExpect(content().string(containsString("已解析")))
                .andExpect(content().string(containsString("HR_STATUS='A'")))
                .andExpect(content().string(containsString("<strong>张三</strong>")))
                .andExpect(content().string(containsString("<table class=\"hr-md-table\">")))
                .andExpect(content().string(containsString("&lt;script&gt;alert(1)&lt;/script&gt;")))
                .andExpect(content().string(not(containsString("<script>alert(1)</script>"))))
                .andExpect(content().string(containsString("本次执行流程")))
                .andExpect(content().string(containsString("继续查询 / 调整条件")));

        verify(ontologyTool).execute(any(), eq(Map.of(
                "mentions", "人才画像,在职",
                "context", "人资工作台-人才画像")));
        verify(profileTool).execute(any(), eq(Map.of("key", "10801120", "kind", "tech")));

        ArgumentCaptor<Map<String, Object>> detailCaptor = ArgumentCaptor.forClass(Map.class);
        verify(persistence).recordAudit(eq("tenant_001"), eq("user_001"), eq("HUMAN"),
                eq("HR_WORKBENCH_RUN"), eq("inloe_hr_talent_profile"), detailCaptor.capture());
        Map<String, Object> detail = detailCaptor.getValue();
        assertThat(detail)
                .containsEntry("scene", "profile")
                .containsEntry("tool", "inloe_hr_talent_profile")
                .containsEntry("tools", "inloe_hr_ontology_resolve,inloe_hr_talent_profile")
                .containsEntry("status", "OK")
                .containsEntry("resultOk", true)
                .containsEntry("truncated", false)
                .containsEntry("paramKeys", "key,kind");
        assertThat(detail).doesNotContainKeys("key", "content", "keyword");
        assertThat(detail.toString()).doesNotContain("10801120").doesNotContain("张三");
    }

    @Test
    void recommendRunRendersCandidateProfileActionsAndPassesFilters() throws Exception {
        when(ontologyTool.execute(any(), any())).thenReturn(ontology());
        when(recommendTool.execute(any(), any())).thenReturn(markdown("""
                # 财务核算专员 · 岗位人才推荐
                ## 推荐结果
                | 排名 | EMPLID | NAME | 评分 |
                | --- | --- | --- | --- |
                | 1 | 10830003 | 测试候选人 | 82.5 |
                """));

        mvc.perform(post("/workbench/hr/run")
                        .param("scene", "recommend")
                        .param("keyword", "财务核算专员")
                        .param("top", "3")
                        .param("pool", "100")
                        .param("minWorkYears", "2")
                        .param("maxWorkYears", "10")
                        .with(user(principal("ADMIN")))
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("岗位人才推荐洞察结果")))
                .andExpect(content().string(containsString("inloe_hr_talent_recommend")))
                .andExpect(content().string(containsString("<th>下一步</th>")))
                .andExpect(content().string(containsString("data-scene=\"profile\"")))
                .andExpect(content().string(containsString("value=\"10830003\"")))
                .andExpect(content().string(containsString("name=\"_csrf\"")));

        verify(ontologyTool).execute(any(), eq(Map.of(
                "mentions", "财务核算专员,在职",
                "context", "人资工作台-岗位人才推荐")));
        verify(recommendTool).execute(any(), eq(Map.of(
                "keyword", "财务核算专员",
                "top", 3,
                "pool", 100,
                "minWorkYears", 2.0,
                "maxWorkYears", 10.0)));
        verify(profileTool, never()).execute(any(), any());
        verify(persistence).recordAudit(eq("tenant_001"), eq("user_001"), eq("HUMAN"),
                eq("HR_WORKBENCH_RUN"), eq("inloe_hr_talent_recommend"), any());
    }

    @Test
    void reserveRunUsesReserveToolAndReserveMentions() throws Exception {
        when(ontologyTool.execute(any(), any())).thenReturn(ontology());
        when(reserveTool.execute(any(), any())).thenReturn(markdown("""
                # 财务管理部门正职 · 岗位人才储备
                ## Ready-Now（R）
                | 排名 | EMPLID | NAME | 层级 |
                | --- | --- | --- | --- |
                | 1 | 10830001 | 储备候选人 | R |
                """));

        mvc.perform(post("/workbench/hr/run")
                        .param("scene", "reserve")
                        .param("keyword", "财务管理部门正职")
                        .with(user(principal("ANALYST")))
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("岗位人才储备洞察结果")))
                .andExpect(content().string(containsString("inloe_hr_talent_reserve")))
                .andExpect(content().string(containsString("Ready-Now（R）")))
                .andExpect(content().string(containsString("value=\"10830001\"")));

        verify(ontologyTool).execute(any(), eq(Map.of(
                "mentions", "财务管理部门正职,后备梯队,在职",
                "context", "人资工作台-岗位人才储备")));
        verify(reserveTool).execute(any(), eq(Map.of("keyword", "财务管理部门正职", "top", 10)));
    }

    @Test
    void validationFailureRejectsBeforeCallingToolsAndAuditsRejected() throws Exception {
        mvc.perform(post("/workbench/hr/run")
                        .param("scene", "profile")
                        .with(user(principal("ANALYST")))
                        .with(csrf()))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(containsString("参数校验未通过")))
                .andExpect(content().string(containsString("请填写员工姓名或工号")))
                .andExpect(content().string(containsString("调整条件并重试")));

        verify(ontologyTool, never()).execute(any(), any());
        verify(profileTool, never()).execute(any(), any());
        verify(persistence).recordAudit(eq("tenant_001"), eq("user_001"), eq("HUMAN"),
                eq("HR_WORKBENCH_RUN"), eq("inloe_hr_talent_profile"), any());

        mvc.perform(post("/workbench/hr/run")
                        .param("scene", "recommend")
                        .param("keyword", "财务核算专员")
                        .param("minWorkYears", "10")
                        .param("maxWorkYears", "2")
                        .with(user(principal("ANALYST")))
                        .with(csrf()))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(containsString("minWorkYears 不能大于 maxWorkYears")));
        verify(recommendTool, never()).execute(any(), any());

        mvc.perform(post("/workbench/hr/run")
                        .param("scene", "profile")
                        .param("key", "-bad")
                        .with(user(principal("ANALYST")))
                        .with(csrf()))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(containsString("姓名或工号不能以 - 开头")));
        verify(profileTool, never()).execute(any(), any());
    }

    @Test
    void ontologyFailureMapsUpstreamStatusAndKeepsRetryForm() throws Exception {
        when(ontologyTool.execute(any(), any()))
                .thenThrow(new BidToolException(503, "HR_BRIDGE_UNAVAILABLE", "HR 只读桥接不可用"));

        mvc.perform(post("/workbench/hr/run")
                        .param("scene", "profile")
                        .param("key", "10801120")
                        .with(user(principal("ANALYST")))
                        .with(csrf()))
                .andExpect(status().isServiceUnavailable())
                .andExpect(content().string(containsString("流程未完成")))
                .andExpect(content().string(containsString("HR_BRIDGE_UNAVAILABLE")))
                .andExpect(content().string(containsString("HR 只读桥接暂不可用")))
                .andExpect(content().string(containsString("调整条件并重试")))
                .andExpect(content().string(containsString("value=\"10801120\"")));

        verify(profileTool, never()).execute(any(), any());
        verify(persistence).recordAudit(eq("tenant_001"), eq("user_001"), eq("HUMAN"),
                eq("HR_WORKBENCH_RUN"), eq("inloe_hr_talent_profile"), any());
    }

    @Test
    void toolTimeoutKeepsOntologyTraceAndReturnsGatewayTimeout() throws Exception {
        when(ontologyTool.execute(any(), any())).thenReturn(ontology());
        when(recommendTool.execute(any(), any()))
                .thenThrow(new BidToolException(504, "HR_BRIDGE_TIMEOUT", "HR 桥接执行超时"));

        mvc.perform(post("/workbench/hr/run")
                        .param("scene", "recommend")
                        .param("keyword", "财务核算专员")
                        .with(user(principal("ADMIN")))
                        .with(csrf()))
                .andExpect(status().isGatewayTimeout())
                .andExpect(content().string(containsString("HR_BRIDGE_TIMEOUT")))
                .andExpect(content().string(containsString("HR 桥接执行超时")))
                .andExpect(content().string(containsString("执行超时，请减少 Top / 人才池或缩小工龄范围后重试")))
                .andExpect(content().string(containsString("ontology_v1")));

        verify(persistence).recordAudit(eq("tenant_001"), eq("user_001"), eq("HUMAN"),
                eq("HR_WORKBENCH_RUN"), eq("inloe_hr_talent_recommend"), any());
    }

    @Test
    void noMatchResultReturnsOkWithWarningAndWarnTrace() throws Exception {
        when(ontologyTool.execute(any(), any())).thenReturn(ontology());
        when(profileTool.execute(any(), any())).thenReturn(
                Map.of("ok", false, "format", "markdown", "content", "未找到符合条件的人员", "truncated", false));

        mvc.perform(post("/workbench/hr/run")
                        .param("scene", "profile")
                        .param("key", "不存在的员工")
                        .with(user(principal("ANALYST")))
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("未找到符合条件的候选人或结果不完整")))
                .andExpect(content().string(containsString("未找到符合条件的人员")))
                .andExpect(content().string(containsString("无匹配/不完整")));

        verify(persistence).recordAudit(eq("tenant_001"), eq("user_001"), eq("HUMAN"),
                eq("HR_WORKBENCH_RUN"), eq("inloe_hr_talent_profile"), any());
    }

    @Test
    void unknownSceneOrInvalidKindReturnsClientError() throws Exception {
        mvc.perform(post("/workbench/hr/run")
                        .param("scene", "bogus")
                        .with(user(principal("ANALYST")))
                        .with(csrf()))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(containsString("不支持的洞察场景")));

        mvc.perform(post("/workbench/hr/run")
                        .param("scene", "profile")
                        .param("key", "10801120")
                        .param("kind", "unknown")
                        .with(user(principal("ANALYST")))
                        .with(csrf()))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(containsString("画像视角")));

        verify(ontologyTool, never()).execute(any(), any());
        verify(profileTool, never()).execute(any(), any());
    }
}
