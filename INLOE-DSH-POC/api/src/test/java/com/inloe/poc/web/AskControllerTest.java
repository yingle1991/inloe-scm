package com.inloe.poc.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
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
    void submitterIsForbidden() throws Exception {
        when(askService.list(any(), eq(20))).thenThrow(new AccessDeniedException("问数仅对分析岗开放"));

        mvc.perform(get("/api/ask/conversations").with(user(principal("SUBMITTER"))))
                .andExpect(status().isForbidden());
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
        when(askService.ask(any(), eq("ask_1"), eq("谁是中标最多的供应商？"), eq("req-1")))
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
