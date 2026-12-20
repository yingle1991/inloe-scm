package com.inloe.poc.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inloe.poc.ask.AskDtos;
import com.inloe.poc.ask.AskService;
import com.inloe.poc.auth.LogoutAuditHandler;
import com.inloe.poc.auth.PilotAuthProperties;
import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.auth.SecurityConfig;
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

@WebMvcTest(controllers = AskController.class)
@Import(SecurityConfig.class)
@EnableConfigurationProperties(PilotAuthProperties.class)
class AskControllerTest {

    @Autowired
    private MockMvc mvc;

    @MockBean
    private AskService askService;

    @MockBean
    private LogoutAuditHandler logoutAuditHandler;

    @Test
    void analystCanListConversations() throws Exception {
        when(askService.list(any(), eq(20))).thenReturn(List.of(
                new AskDtos.ConversationView("ask_1", "问数", null, "2026-12-07T06:00:00Z", 2)));

        mvc.perform(get("/api/ask/conversations").with(user(principal("ANALYST"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].conversationId").value("ask_1"));
    }

    @Test
    void accessDeniedMapsToForbidden() throws Exception {
        when(askService.list(any(), eq(20))).thenThrow(new AccessDeniedException("当前角色无权使用智能助手"));

        mvc.perform(get("/api/ask/conversations").with(user(principal("GUEST"))))
                .andExpect(status().isForbidden());
    }

    @Test
    void submitterCanListConversations() throws Exception {
        when(askService.list(any(), eq(20))).thenReturn(List.of());

        mvc.perform(get("/api/ask/conversations").with(user(principal("SUBMITTER"))))
                .andExpect(status().isOk());
    }

    @Test
    void detailReturnsResolvedActions() throws Exception {
        when(askService.detail(any(), eq("ask_1"))).thenReturn(new AskDtos.ConversationDetail(
                new AskDtos.ConversationView("ask_1", "问数", null, "2026-12-07T06:00:00Z", 1),
                List.of(new AskDtos.MessageView("asm_1", "assistant", "可从上传入口进入。", "DONE", "task_1",
                        List.of(), List.of(), List.of(), List.of(),
                        List.of(Map.of("type", "navigate", "target", "bid.documents.upload",
                                "label", "打开项目文件上传入口",
                                "url", "/workbench/bid/documents?projectId=project_001#bid-upload")),
                        null, "2026-12-07T06:00:00Z"))));

        mvc.perform(get("/api/ask/conversations/ask_1").with(user(principal("ADMIN"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages[0].actions[0].target").value("bid.documents.upload"))
                .andExpect(jsonPath("$.messages[0].actions[0].url")
                        .value("/workbench/bid/documents?projectId=project_001#bid-upload"));
    }

    @Test
    void askRequiresCsrf() throws Exception {
        mvc.perform(post("/api/ask/conversations/ask_1/messages")
                        .with(user(principal("ANALYST")))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"谁是中标最多的供应商？\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void askReturnsAcceptedTask() throws Exception {
        when(askService.ask(any(), eq("ask_1"), eq("谁是中标最多的供应商？"), eq("req-1"), isNull()))
                .thenReturn(new AskDtos.AskAccepted("ask_1", "asm_1", "task_1", "QUEUED"));

        mvc.perform(post("/api/ask/conversations/ask_1/messages")
                        .with(user(principal("ANALYST")))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"谁是中标最多的供应商？\",\"clientRequestId\":\"req-1\"}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.taskId").value("task_1"));
    }

    @Test
    void askForwardsWhitelistedPageKey() throws Exception {
        when(askService.ask(any(), eq("ask_1"), eq("人资工作台在哪里？"), eq("req-2"), eq("hr")))
                .thenReturn(new AskDtos.AskAccepted("ask_1", "asm_2", "task_2", "QUEUED"));

        mvc.perform(post("/api/ask/conversations/ask_1/messages")
                        .with(user(principal("ADMIN")))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"人资工作台在哪里？\",\"clientRequestId\":\"req-2\",\"page\":\"hr\"}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.taskId").value("task_2"));
    }

    @Test
    void invalidPageKeyIsRejected() throws Exception {
        mvc.perform(post("/api/ask/conversations/ask_1/messages")
                        .with(user(principal("ANALYST")))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"你好\",\"page\":\"../admin\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void contextReturnsPageSuggestionsAndCapabilities() throws Exception {
        when(askService.context(any(), eq("hr"))).thenReturn(new AskDtos.AskContextView(
                "hr", "人资工作台", "人资洞察 · 组织口径 · 按权限",
                List.of("打开人资工作台", "打开任务看板"),
                List.of("知识库", "项目证据", "人资洞察")));

        mvc.perform(get("/api/ask/context").param("page", "hr").with(user(principal("ADMIN"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value("hr"))
                .andExpect(jsonPath("$.label").value("人资工作台"))
                .andExpect(jsonPath("$.suggestions[0]").value("打开人资工作台"))
                .andExpect(jsonPath("$.capabilities[2]").value("人资洞察"));
    }

    @Test
    void blankQuestionIsRejected() throws Exception {
        mvc.perform(post("/api/ask/conversations/ask_1/messages")
                        .with(user(principal("ANALYST")))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"  \"}"))
                .andExpect(status().isBadRequest());
    }

    private static PilotUserPrincipal principal(String role) {
        return new PilotUserPrincipal("usr_test", "tester", "hash", "测试用户",
                "tenant_001", "project_001", role, true, (Instant) null);
    }
}
