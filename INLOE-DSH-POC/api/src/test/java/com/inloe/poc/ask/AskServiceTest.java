package com.inloe.poc.ask;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.gateway.AgentGatewayClient;
import com.inloe.poc.persistence.TaskPersistence;
import com.inloe.poc.web.ApiDtos;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.server.ResponseStatusException;

class AskServiceTest {

    private AgentGatewayClient gateway;
    private AskConversationRepository repository;
    private AskCitationVerifier verifier;
    private AskRateLimiter rateLimiter;
    private TaskPersistence persistence;
    private AskService service;

    @BeforeEach
    void setUp() {
        gateway = mock(AgentGatewayClient.class);
        repository = mock(AskConversationRepository.class);
        verifier = mock(AskCitationVerifier.class);
        rateLimiter = mock(AskRateLimiter.class);
        persistence = mock(TaskPersistence.class);
        service = new AskService(gateway, repository, verifier, rateLimiter,
                new AskProperties(20, 8), persistence);
    }

    @Test
    void askCreatesTaskWithHistoryAndAudits() {
        PilotUserPrincipal user = principal("ANALYST");
        when(repository.findConversation("tenant_001", "usr_test", "ask_1"))
                .thenReturn(Optional.of(conversation()));
        when(repository.findMessageByRequest("ask_1", "req-1")).thenReturn(Optional.empty());
        when(rateLimiter.allow("tenant_001:usr_test")).thenReturn(true);
        when(repository.recentCompletedMessages("ask_1", 8)).thenReturn(List.of(
                message("asm_u0", "user", "本项目有哪些资格条款？", "DONE", null),
                message("asm_a0", "assistant", "共 3 条资格条款。", "DONE", "task_0")));
        when(gateway.createTask(any(), eq("tenant_001"), eq("usr_test")))
                .thenReturn(Map.of("taskId", "task_1", "state", "QUEUED"));

        AskDtos.AskAccepted accepted = service.ask(user, "ask_1", "近一年中标金额最高的供应商？", "req-1");

        assertThat(accepted.taskId()).isEqualTo("task_1");
        assertThat(accepted.state()).isEqualTo("QUEUED");
        ArgumentCaptor<ApiDtos.CreateTaskRequest> request = ArgumentCaptor.forClass(ApiDtos.CreateTaskRequest.class);
        verify(gateway).createTask(request.capture(), eq("tenant_001"), eq("usr_test"));
        assertThat(request.getValue().taskType()).isEqualTo("bid-ask");
        assertThat(request.getValue().agentProfile()).isEqualTo("bid-ask");
        assertThat(request.getValue().input().requirements()).isEqualTo("近一年中标金额最高的供应商？");
        assertThat(request.getValue().input().history()).hasSize(2);
        assertThat(request.getValue().context().approvalRequired()).isFalse();
        verify(repository, times(2)).insertMessage(eq("tenant_001"), eq("usr_test"), any(), any());
        verify(repository, times(2)).attachTask(anyString(), eq("task_1"));
        verify(persistence).recordAudit(eq("tenant_001"), eq("usr_test"), eq("HUMAN"),
                eq("ASK_QUERY"), eq("ask_1"), any());
    }

    @Test
    void duplicateRequestReturnsExistingTaskWithoutCallingGateway() {
        PilotUserPrincipal user = principal("ANALYST");
        when(repository.findConversation("tenant_001", "usr_test", "ask_1"))
                .thenReturn(Optional.of(conversation()));
        when(repository.findMessageByRequest("ask_1", "req-1"))
                .thenReturn(Optional.of(message("asm_u1", "user", "问题", "DONE", "task_1")));
        when(repository.findAssistantByTask("ask_1", "task_1"))
                .thenReturn(Optional.of(message("asm_a1", "assistant", null, "RUNNING", "task_1")));

        AskDtos.AskAccepted accepted = service.ask(user, "ask_1", "问题", "req-1");

        assertThat(accepted.messageId()).isEqualTo("asm_a1");
        assertThat(accepted.taskId()).isEqualTo("task_1");
        verify(gateway, never()).createTask(any(), any(), any());
    }

    @Test
    void rateLimitedRejectsBeforePersisting() {
        PilotUserPrincipal user = principal("ANALYST");
        when(repository.findConversation("tenant_001", "usr_test", "ask_1"))
                .thenReturn(Optional.of(conversation()));
        when(repository.findMessageByRequest("ask_1", "req-1")).thenReturn(Optional.empty());
        when(rateLimiter.allow("tenant_001:usr_test")).thenReturn(false);

        assertThatThrownBy(() -> service.ask(user, "ask_1", "问题", "req-1"))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(e -> assertThat(((ResponseStatusException) e).getStatusCode())
                        .isEqualTo(HttpStatus.TOO_MANY_REQUESTS));
        verify(repository, never()).insertMessage(any(), any(), any(), any());
    }

    @Test
    void nonAnalystIsDenied() {
        assertThatThrownBy(() -> service.list(principal("SUBMITTER"), 20))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void adminWithoutProjectUsesTenantDefaultProject() {
        PilotUserPrincipal admin = new PilotUserPrincipal("usr_test", "tester", "hash", "管理员",
                "tenant_001", null, "ADMIN", true, null);
        when(repository.defaultProject("tenant_001")).thenReturn(Optional.of("project_001"));
        when(repository.findConversation(eq("tenant_001"), eq("usr_test"), anyString()))
                .thenReturn(Optional.of(conversation()));

        AskDtos.ConversationDetail detail = service.create(admin, null);

        assertThat(detail.messages()).isEmpty();
        verify(repository).insertConversation(anyString(), eq("tenant_001"), eq("project_001"),
                eq("usr_test"), eq("新对话"), any());
    }

    @Test
    void detailRefreshCompletesAndVerifiesCitations() {
        PilotUserPrincipal user = principal("ANALYST");
        when(repository.findConversation("tenant_001", "usr_test", "ask_1"))
                .thenReturn(Optional.of(conversation()));
        when(repository.runningAssistantMessages("ask_1"))
                .thenReturn(List.of(message("asm_a1", "assistant", null, "RUNNING", "task_1")));
        when(gateway.getTask("task_1", "tenant_001")).thenReturn(Map.of(
                "state", "COMPLETED",
                "result", Map.of(
                        "status", "succeeded",
                        "answer", "结论：盾石信息",
                        "citations", List.of(Map.of("kind", "clause", "id", "cl_1")),
                        "limits", List.of("T+1 数据"))));
        when(verifier.verify(eq("tenant_001"), eq("project_001"), anyList()))
                .thenReturn(new AskCitationVerifier.Result(
                        List.of(Map.of("kind", "clause", "id", "cl_1", "verified", true)), 1, 1, 0));
        when(repository.completeAssistant(eq("asm_a1"), eq("结论：盾石信息"), eq("DONE"),
                anyList(), anyList(), anyList(), anyList(), isNull())).thenReturn(1);
        when(repository.listMessages("ask_1", 200)).thenReturn(List.of(
                message("asm_u1", "user", "谁是中标最多的供应商？", "DONE", "task_1"),
                message("asm_a1", "assistant", "结论：盾石信息", "DONE", "task_1")));

        AskDtos.ConversationDetail detail = service.detail(user, "ask_1");

        assertThat(detail.messages()).hasSize(2);
        assertThat(detail.messages().get(1).status()).isEqualTo("DONE");
        verify(repository).completeAssistant(eq("asm_a1"), eq("结论：盾石信息"), eq("DONE"),
                anyList(), anyList(), anyList(), anyList(), isNull());
        verify(persistence).recordAudit(eq("tenant_001"), eq("usr_test"), eq("HUMAN"),
                eq("ASK_QUERY_RESULT"), eq("ask_1"), any());
    }

    @Test
    void detailRefreshMarksFailedTask() {
        PilotUserPrincipal user = principal("ANALYST");
        when(repository.findConversation("tenant_001", "usr_test", "ask_1"))
                .thenReturn(Optional.of(conversation()));
        when(repository.runningAssistantMessages("ask_1"))
                .thenReturn(List.of(message("asm_a1", "assistant", null, "RUNNING", "task_1")));
        when(gateway.getTask("task_1", "tenant_001"))
                .thenReturn(Map.of("state", "TIMEOUT", "errorCode", "GW_TASK_TIMEOUT"));
        when(repository.failAssistant(eq("asm_a1"), eq("GW_TASK_TIMEOUT"), anyList())).thenReturn(1);
        when(repository.listMessages("ask_1", 200)).thenReturn(List.of());

        service.detail(user, "ask_1");

        verify(repository).failAssistant(eq("asm_a1"), eq("GW_TASK_TIMEOUT"), anyList());
        verify(repository, never()).completeAssistant(any(), any(), any(), anyList(), anyList(),
                anyList(), anyList(), any());
    }

    private static PilotUserPrincipal principal(String role) {
        return new PilotUserPrincipal("usr_test", "tester", "hash", "测试用户",
                "tenant_001", "project_001", role, true, null);
    }

    private static AskConversationRepository.Conversation conversation() {
        return new AskConversationRepository.Conversation("ask_1", "tenant_001", "project_001",
                "usr_test", "问数", "ACTIVE", Instant.now(), Instant.now(), 0);
    }

    private static AskConversationRepository.Message message(String id, String role, String content,
            String status, String taskId) {
        return new AskConversationRepository.Message(id, "ask_1", role, content, status, taskId, null,
                List.of(), List.of(), List.of(), List.of(), null, Instant.now());
    }
}
