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
        assertThat(request.getValue().context().toolAllowlist())
                .contains("inloe_data_procurement_summary", "inloe_hr_talent_profile", "inloe_task_list")
                .doesNotContain("inloe_materials_overview");
        verify(repository, times(2)).insertMessage(eq("tenant_001"), eq("usr_test"), any(), any());
        verify(repository, times(2)).attachTask(anyString(), eq("task_1"));
        verify(persistence).recordAudit(eq("tenant_001"), eq("usr_test"), eq("HUMAN"),
                eq("ASK_QUERY"), eq("ask_1"), any());
    }

    @Test
    void askCarriesWhitelistedPageContextAndAuditsPage() {
        PilotUserPrincipal user = principal("ANALYST");
        when(repository.findConversation("tenant_001", "usr_test", "ask_1"))
                .thenReturn(Optional.of(conversation()));
        when(repository.findMessageByRequest("ask_1", "req-page")).thenReturn(Optional.empty());
        when(rateLimiter.allow("tenant_001:usr_test")).thenReturn(true);
        when(repository.recentCompletedMessages("ask_1", 8)).thenReturn(List.of());
        when(gateway.createTask(any(), eq("tenant_001"), eq("usr_test")))
                .thenReturn(Map.of("taskId", "task_page", "state", "QUEUED"));

        service.ask(user, "ask_1", "人资工作台在哪里？", "req-page", "hr");

        ArgumentCaptor<ApiDtos.CreateTaskRequest> request = ArgumentCaptor.forClass(ApiDtos.CreateTaskRequest.class);
        verify(gateway).createTask(request.capture(), eq("tenant_001"), eq("usr_test"));
        assertThat(request.getValue().input().pageContext())
                .isNotNull()
                .extracting(ApiDtos.CreateTaskRequest.Input.PageContext::key,
                        ApiDtos.CreateTaskRequest.Input.PageContext::label)
                .containsExactly("hr", "人资工作台");
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> audit = ArgumentCaptor.forClass(Map.class);
        verify(persistence).recordAudit(eq("tenant_001"), eq("usr_test"), eq("HUMAN"),
                eq("ASK_QUERY"), eq("ask_1"), audit.capture());
        assertThat(audit.getValue()).containsEntry("page", "hr");
    }

    @Test
    void askDropsUnknownPageContext() {
        PilotUserPrincipal user = principal("ANALYST");
        when(repository.findConversation("tenant_001", "usr_test", "ask_1"))
                .thenReturn(Optional.of(conversation()));
        when(repository.findMessageByRequest("ask_1", "req-bad")).thenReturn(Optional.empty());
        when(rateLimiter.allow("tenant_001:usr_test")).thenReturn(true);
        when(repository.recentCompletedMessages("ask_1", 8)).thenReturn(List.of());
        when(gateway.createTask(any(), eq("tenant_001"), eq("usr_test")))
                .thenReturn(Map.of("taskId", "task_bad", "state", "QUEUED"));

        service.ask(user, "ask_1", "你好", "req-bad", "未知页面");

        ArgumentCaptor<ApiDtos.CreateTaskRequest> request = ArgumentCaptor.forClass(ApiDtos.CreateTaskRequest.class);
        verify(gateway).createTask(request.capture(), eq("tenant_001"), eq("usr_test"));
        assertThat(request.getValue().input().pageContext()).isNull();
    }

    @Test
    void listDerivesCapabilityLabelsPerConversation() {
        PilotUserPrincipal user = principal("ANALYST");
        when(repository.listConversations("tenant_001", "usr_test", 20))
                .thenReturn(List.of(conversation()));
        when(repository.conversationCapabilities("tenant_001", "usr_test"))
                .thenReturn(Map.of("ask_1", List.of(
                        new AskConversationRepository.CapabilityTrace(
                                List.of("inloe_kb_query", "inloe_data_deal_query"), List.of("data")),
                        new AskConversationRepository.CapabilityTrace(
                                List.of("inloe_hr_talent_profile"), List.of()))));

        List<AskDtos.ConversationView> views = service.list(user, 20);

        assertThat(views).hasSize(1);
        assertThat(views.get(0).capabilities())
                .containsExactly("知识库", "招采数仓", "人资洞察");
    }

    @Test
    void detailDerivesCapabilitiesFromMessages() {
        PilotUserPrincipal user = principal("ANALYST");
        when(repository.findConversation("tenant_001", "usr_test", "ask_1"))
                .thenReturn(Optional.of(conversation()));
        when(repository.runningAssistantMessages("ask_1")).thenReturn(List.of());
        when(repository.listMessages("ask_1", 200)).thenReturn(List.of(
                message("asm_u1", "user", "本项目有哪些资格条款？", "DONE", "task_1"),
                new AskConversationRepository.Message("asm_a1", "ask_1", "assistant", "共 3 条。", "DONE",
                        "task_1", null, List.of(Map.of("kind", "clause", "id", "cl_1")),
                        List.of(), List.of("inloe_bid_clause_list"), List.of(), List.of(), null, Instant.now())));

        AskDtos.ConversationDetail detail = service.detail(user, "ask_1");

        assertThat(detail.conversation().capabilities()).containsExactly("项目证据");
    }

    @Test
    void contextReturnsPageAndRoleScopedRecommendations() {
        AskDtos.AskContextView admin = service.context(principal("ADMIN"), "hr");
        assertThat(admin.page()).isEqualTo("hr");
        assertThat(admin.label()).isEqualTo("人资工作台");
        assertThat(admin.suggestions()).contains("打开人资工作台", "打开任务看板");
        assertThat(admin.capabilities()).contains("招采数仓", "人资洞察", "企业资料");

        AskDtos.AskContextView supplier = service.context(principal("SUPPLIER"), "hr");
        assertThat(supplier.page()).isEqualTo("hr");
        assertThat(supplier.suggestions()).doesNotContain("打开人资工作台", "打开任务看板");
        assertThat(supplier.capabilities()).contains("企业资料").doesNotContain("招采数仓", "人资洞察");

        AskDtos.AskContextView fallback = service.context(principal("ADMIN"), "not-a-page");
        assertThat(fallback.page()).isEmpty();
        assertThat(fallback.label()).isEqualTo("智能助手");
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
    void unknownRoleIsDenied() {
        assertThatThrownBy(() -> service.list(principal("GUEST"), 20))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void submitterGetsProjectToolsWithoutDataOrHrTools() {
        PilotUserPrincipal user = principal("SUBMITTER");
        when(repository.findConversation("tenant_001", "usr_test", "ask_1"))
                .thenReturn(Optional.of(conversation()));
        when(repository.findMessageByRequest("ask_1", "req-1")).thenReturn(Optional.empty());
        when(rateLimiter.allow("tenant_001:usr_test")).thenReturn(true);
        when(repository.recentCompletedMessages("ask_1", 8)).thenReturn(List.of());
        when(gateway.createTask(any(), eq("tenant_001"), eq("usr_test")))
                .thenReturn(Map.of("taskId", "task_1", "state", "QUEUED"));

        service.ask(user, "ask_1", "我有哪些任务？", "req-1");

        ArgumentCaptor<ApiDtos.CreateTaskRequest> request = ArgumentCaptor.forClass(ApiDtos.CreateTaskRequest.class);
        verify(gateway).createTask(request.capture(), eq("tenant_001"), eq("usr_test"));
        assertThat(request.getValue().context().toolAllowlist())
                .contains("inloe_bid_document_list", "inloe_ontology_query", "inloe_task_list")
                .doesNotContain("inloe_data_supplier_search", "inloe_hr_talent_profile",
                        "inloe_materials_overview");
    }

    @Test
    void supplierGetsMaterialsAndProjectToolsWithoutTaskOrDataTools() {
        PilotUserPrincipal user = principal("SUPPLIER");
        when(repository.findConversation("tenant_001", "usr_test", "ask_1"))
                .thenReturn(Optional.of(conversation()));
        when(repository.findMessageByRequest("ask_1", "req-1")).thenReturn(Optional.empty());
        when(rateLimiter.allow("tenant_001:usr_test")).thenReturn(true);
        when(repository.recentCompletedMessages("ask_1", 8)).thenReturn(List.of());
        when(gateway.createTask(any(), eq("tenant_001"), eq("usr_test")))
                .thenReturn(Map.of("taskId", "task_1", "state", "QUEUED"));

        service.ask(user, "ask_1", "我的企业资料和资质情况如何？", "req-1");

        ArgumentCaptor<ApiDtos.CreateTaskRequest> request = ArgumentCaptor.forClass(ApiDtos.CreateTaskRequest.class);
        verify(gateway).createTask(request.capture(), eq("tenant_001"), eq("usr_test"));
        assertThat(request.getValue().context().toolAllowlist())
                .contains("inloe_bid_clause_list", "inloe_materials_overview")
                .doesNotContain("inloe_task_list", "inloe_data_supplier_search",
                        "inloe_hr_talent_profile");
    }

    @Test
    void nonAdminWithoutProjectCannotCreateConversation() {
        PilotUserPrincipal supplier = new PilotUserPrincipal("usr_test", "tester", "hash", "供应商",
                "tenant_001", null, "SUPPLIER", true, null);
        assertThatThrownBy(() -> service.create(supplier, null))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(e -> assertThat(((ResponseStatusException) e).getStatusCode())
                        .isEqualTo(HttpStatus.CONFLICT));
        verify(repository, never()).insertConversation(any(), any(), any(), any(), any(), any());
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
                anyList(), anyList(), anyList(), anyList(), anyList(), isNull())).thenReturn(1);
        when(repository.listMessages("ask_1", 200)).thenReturn(List.of(
                message("asm_u1", "user", "谁是中标最多的供应商？", "DONE", "task_1"),
                message("asm_a1", "assistant", "结论：盾石信息", "DONE", "task_1")));

        AskDtos.ConversationDetail detail = service.detail(user, "ask_1");

        assertThat(detail.messages()).hasSize(2);
        assertThat(detail.messages().get(1).status()).isEqualTo("DONE");
        verify(repository).completeAssistant(eq("asm_a1"), eq("结论：盾石信息"), eq("DONE"),
                anyList(), anyList(), anyList(), anyList(), anyList(), isNull());
        verify(persistence).recordAudit(eq("tenant_001"), eq("usr_test"), eq("HUMAN"),
                eq("ASK_QUERY_RESULT"), eq("ask_1"), any());
    }

    @Test
    void detailRefreshMapsWhitelistedActionAndDropsForgedOnes() {
        PilotUserPrincipal admin = principal("ADMIN");
        when(repository.findConversation("tenant_001", "usr_test", "ask_1"))
                .thenReturn(Optional.of(conversation()));
        when(repository.runningAssistantMessages("ask_1"))
                .thenReturn(List.of(message("asm_a1", "assistant", null, "RUNNING", "task_1")));
        when(gateway.getTask("task_1", "tenant_001")).thenReturn(Map.of(
                "state", "COMPLETED",
                "result", Map.of(
                        "status", "succeeded",
                        "answer", "可以从项目文件页上传。",
                        "actions", List.of(
                                Map.of("type", "navigate", "target", "bid.documents.upload",
                                        "label", "伪造文案", "url", "https://evil.example/"),
                                Map.of("type", "navigate", "target", "bid.documents.upload"),
                                Map.of("type", "navigate", "target", "https://evil.example/"),
                                Map.of("type", "open", "target", "bid.documents.list"),
                                Map.of("type", "navigate", "target", "bid.documents.list")))));
        when(verifier.verify(eq("tenant_001"), eq("project_001"), anyList()))
                .thenReturn(new AskCitationVerifier.Result(List.of(), 0, 0, 0));
        when(repository.completeAssistant(anyString(), anyString(), eq("DONE"), anyList(), anyList(),
                anyList(), anyList(), anyList(), isNull())).thenReturn(1);
        when(repository.listMessages("ask_1", 200)).thenReturn(List.of());

        service.detail(admin, "ask_1");

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Map<String, Object>>> actions = ArgumentCaptor.forClass(List.class);
        verify(repository).completeAssistant(eq("asm_a1"), eq("可以从项目文件页上传。"), eq("DONE"),
                anyList(), anyList(), anyList(), anyList(), actions.capture(), isNull());
        assertThat(actions.getValue()).hasSize(2);
        assertThat(actions.getValue().get(0))
                .containsEntry("type", "navigate")
                .containsEntry("target", "bid.documents.upload")
                .containsEntry("label", "打开项目文件上传入口")
                .containsEntry("url", "/workbench/bid/documents?projectId=project_001#bid-upload");
        assertThat(actions.getValue().get(1))
                .containsEntry("target", "bid.documents.list")
                .containsEntry("url", "/workbench/bid/documents?projectId=project_001");
    }

    @Test
    void detailRefreshDropsUploadActionForAnalystButKeepsReadOnlyTarget() {
        PilotUserPrincipal analyst = principal("ANALYST");
        when(repository.findConversation("tenant_001", "usr_test", "ask_1"))
                .thenReturn(Optional.of(conversation()));
        when(repository.runningAssistantMessages("ask_1"))
                .thenReturn(List.of(message("asm_a1", "assistant", null, "RUNNING", "task_1")));
        when(gateway.getTask("task_1", "tenant_001")).thenReturn(Map.of(
                "state", "COMPLETED",
                "result", Map.of(
                        "status", "succeeded",
                        "answer", "上传入口仅提交人/供应商/管理员可操作。",
                        "actions", List.of(
                                Map.of("type", "navigate", "target", "bid.documents.upload"),
                                Map.of("type", "navigate", "target", "bid.documents.list")))));
        when(verifier.verify(eq("tenant_001"), eq("project_001"), anyList()))
                .thenReturn(new AskCitationVerifier.Result(List.of(), 0, 0, 0));
        when(repository.completeAssistant(anyString(), anyString(), eq("DONE"), anyList(), anyList(),
                anyList(), anyList(), anyList(), isNull())).thenReturn(1);
        when(repository.listMessages("ask_1", 200)).thenReturn(List.of());

        service.detail(analyst, "ask_1");

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Map<String, Object>>> actions = ArgumentCaptor.forClass(List.class);
        verify(repository).completeAssistant(eq("asm_a1"), anyString(), eq("DONE"),
                anyList(), anyList(), anyList(), anyList(), actions.capture(), isNull());
        assertThat(actions.getValue()).extracting(item -> item.get("target"))
                .containsExactly("bid.documents.list");
    }

    @Test
    void detailRefreshDropsActionsWhenAnswerFailed() {
        PilotUserPrincipal admin = principal("ADMIN");
        when(repository.findConversation("tenant_001", "usr_test", "ask_1"))
                .thenReturn(Optional.of(conversation()));
        when(repository.runningAssistantMessages("ask_1"))
                .thenReturn(List.of(message("asm_a1", "assistant", null, "RUNNING", "task_1")));
        when(gateway.getTask("task_1", "tenant_001")).thenReturn(Map.of(
                "state", "COMPLETED",
                "result", Map.of(
                        "status", "failed",
                        "answer", "",
                        "actions", List.of(Map.of("type", "navigate", "target", "bid.documents.upload")))));
        when(verifier.verify(eq("tenant_001"), eq("project_001"), anyList()))
                .thenReturn(new AskCitationVerifier.Result(List.of(), 0, 0, 0));
        when(repository.completeAssistant(anyString(), eq(""), eq("FAILED"), anyList(), anyList(),
                anyList(), anyList(), anyList(), eq("ASK_MODEL_FAILED"))).thenReturn(1);
        when(repository.listMessages("ask_1", 200)).thenReturn(List.of());

        service.detail(admin, "ask_1");

        verify(repository).completeAssistant(eq("asm_a1"), eq(""), eq("FAILED"), anyList(), anyList(),
                anyList(), anyList(), eq(List.of()), eq("ASK_MODEL_FAILED"));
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
                anyList(), anyList(), anyList(), any());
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
