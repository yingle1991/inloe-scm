package com.inloe.poc.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.inloe.poc.auth.AuthRepository;
import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.bid.tools.BidToolContext;
import com.inloe.poc.bid.tools.BidToolException;
import com.inloe.poc.persistence.TaskPage;
import com.inloe.poc.persistence.TaskSummary;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class AssistantTaskListToolTest {

    private final AuthRepository users = mock(AuthRepository.class);
    private final TaskService tasks = mock(TaskService.class);
    private final AssistantTaskListTool tool = new AssistantTaskListTool(users, tasks);

    @Test
    void submitterListsTasksWithStateAndLimitAndOnlyMetadata() {
        PilotUserPrincipal submitter = principal("SUBMITTER");
        when(users.findById("tenant_001", "usr_submitter")).thenReturn(Optional.of(submitter));
        when(tasks.list(any(), eq(submitter))).thenReturn(new TaskPage(List.of(
                new TaskSummary("task_1", "project_001", "bid-ask", "bid-ask", "RUNNING",
                        "2026-12-19T08:00:00Z", null, false, false, "2026-12-19T07:59:00Z", "usr_submitter")),
                1, 5, 1, false));

        Map<String, Object> out = tool.execute(context("usr_submitter"), Map.of("state", "running", "limit", 5));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) out.get("tasks");
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0)).containsEntry("taskId", "task_1")
                .containsEntry("state", "RUNNING")
                .doesNotContainKeys("result", "answer");
        assertThat(out).containsEntry("total", 1L).containsEntry("size", 5).containsEntry("hasMore", false);
        ArgumentCaptor<TaskListRequest> request = ArgumentCaptor.forClass(TaskListRequest.class);
        verify(tasks).list(request.capture(), eq(submitter));
        assertThat(request.getValue().states()).containsExactly("RUNNING");
        assertThat(request.getValue().size()).isEqualTo(5);
        assertThat(request.getValue().page()).isEqualTo(1);
    }

    @Test
    void supplierAndMissingIdentityAreForbidden() {
        when(users.findById("tenant_001", "usr_supplier")).thenReturn(Optional.of(principal("SUPPLIER")));
        assertThatThrownBy(() -> tool.execute(context("usr_supplier"), Map.of()))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.FORBIDDEN));
        assertThatThrownBy(() -> tool.execute(context(null), Map.of()))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.FORBIDDEN));
        verifyNoInteractions(tasks);
    }

    @Test
    void rejectsInvalidStateAndLimit() {
        PilotUserPrincipal analyst = principal("ANALYST");
        when(users.findById("tenant_001", "usr_analyst")).thenReturn(Optional.of(analyst));

        assertThatThrownBy(() -> tool.execute(context("usr_analyst"), Map.of("state", "UNKNOWN")))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.PARAM_INVALID));
        assertThatThrownBy(() -> tool.execute(context("usr_analyst"), Map.of("limit", 21)))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.PARAM_INVALID));
        verifyNoInteractions(tasks);
    }

    private static BidToolContext context(String userId) {
        return new BidToolContext("tenant_001", null, "project_001", "task_ask", "viewer", null, userId);
    }

    private static PilotUserPrincipal principal(String role) {
        return new PilotUserPrincipal("usr_test", "tester", "hash", "测试用户", "tenant_001",
                "project_001", role, true, null, null, null, null);
    }
}
