package com.inloe.poc.web;

import static org.hamcrest.Matchers.containsString;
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
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inloe.poc.auth.LogoutAuditHandler;
import com.inloe.poc.auth.PilotAuthProperties;
import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.auth.SecurityConfig;
import com.inloe.poc.persistence.TaskLiveHub;
import java.time.Instant;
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

@WebMvcTest(controllers = TaskController.class)
@Import({SecurityConfig.class, GatewayExceptionHandler.class})
@EnableConfigurationProperties(PilotAuthProperties.class)
class TaskControllerTest {

    @Autowired
    private MockMvc mvc;

    @MockBean
    private LogoutAuditHandler logoutAuditHandler;

    @MockBean
    private TaskService tasks;

    @MockBean
    private TaskLiveHub liveHub;

    @Test
    void streamChecksAccessThenRegistersLiveEmitter() throws Exception {
        when(tasks.get(eq("task_live"), any())).thenReturn(Map.of("state", "RUNNING"));

        mvc.perform(get("/api/tasks/task_live/stream")
                        .with(user(principal("SUBMITTER"))))
                .andExpect(request().asyncStarted());

        verify(tasks).get(eq("task_live"), any());
        verify(liveHub).register(eq("task_live"), any());
        verify(liveHub).publish("task_live");
    }

    @Test
    void streamRequiresAuthentication() throws Exception {
        mvc.perform(get("/api/tasks/task_live/stream")).andExpect(status().isUnauthorized());
    }

    @Test
    void thinkingReturnsGatewayEntries() throws Exception {
        when(tasks.thinking(eq("task_live"), any())).thenReturn(Map.of(
                "entries", List.of(Map.of("turn", 1, "step", 2, "text", "先读取招标文件"))));

        mvc.perform(get("/api/tasks/task_live/thinking")
                        .with(user(principal("APPROVER"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.entries[0].text").value("先读取招标文件"));
    }

    @Test
    void approveDelegatesToTaskService() throws Exception {
        when(tasks.approve(eq("task_live"), any(), any())).thenReturn(Map.of("ok", true, "decision", "approve"));

        mvc.perform(post("/api/tasks/task_live/approve")
                        .with(user(principal("APPROVER")))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"approvalId\":\"apr_1\",\"decision\":\"approve\",\"reason\":\"同意\"}"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("approve")));

        ArgumentCaptor<ApiDtos.ApprovalRequest> captor = ArgumentCaptor.forClass(ApiDtos.ApprovalRequest.class);
        verify(tasks).approve(eq("task_live"), captor.capture(), any());
        org.junit.jupiter.api.Assertions.assertEquals("apr_1", captor.getValue().approvalId());
        org.junit.jupiter.api.Assertions.assertEquals("approve", captor.getValue().decision());
        org.junit.jupiter.api.Assertions.assertEquals("同意", captor.getValue().reason());
    }

    private static PilotUserPrincipal principal(String role) {
        return new PilotUserPrincipal("usr_test", "tester", "hash", "测试用户",
                "tenant_001", "project_001", role, true, (Instant) null);
    }
}
