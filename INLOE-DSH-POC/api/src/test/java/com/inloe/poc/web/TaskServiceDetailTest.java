package com.inloe.poc.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.auth.TaskAccessGuard;
import com.inloe.poc.files.DocumentBridge;
import com.inloe.poc.gateway.AgentGatewayClient;
import com.inloe.poc.persistence.ReviewRecord;
import com.inloe.poc.persistence.TaskAccess;
import com.inloe.poc.persistence.TaskEventRecord;
import com.inloe.poc.persistence.TaskEventStreamer;
import com.inloe.poc.persistence.TaskPersistence;
import com.inloe.poc.persistence.TaskProjection;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import com.inloe.poc.metrics.TaskMetrics;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.client.ResourceAccessException;

class TaskServiceDetailTest {

    private final AgentGatewayClient gateway = mock(AgentGatewayClient.class);
    private final TaskPersistence persistence = mock(TaskPersistence.class);
    private final TaskEventStreamer streamer = mock(TaskEventStreamer.class);
    private final TaskAccessGuard guard = mock(TaskAccessGuard.class);
    private final TaskService service = new TaskService(
            gateway, persistence, streamer, guard, emptyProvider(), metrics(), null);

    private final TaskAccess access = new TaskAccess("tenant_001", "project_001", "usr_submitter");
    private final PilotUserPrincipal viewer = new PilotUserPrincipal(
            "usr_approver", "approver1", "hash", "审批人", "tenant_001", "project_001",
            "APPROVER", true, null);

    @BeforeEach
    void setUp() {
        when(persistence.findTaskAccess("task_1")).thenReturn(Optional.of(access));
        when(persistence.recentEvents(eq("task_1"), any(Integer.class))).thenReturn(List.of(
                new TaskEventRecord("evt_1", 1, "TASK_CREATED", Map.of(), Instant.parse("2026-12-05T02:00:00Z"))));
        when(persistence.resolvedReviews("task_1")).thenReturn(List.of(
                new ReviewRecord("rvw_1", "usr_approver", "APPROVE", "ok", Instant.parse("2026-12-05T03:00:00Z"))));
    }

    @Test
    void terminalTaskNeverTouchesGateway() {
        TaskProjection done = projection("COMPLETED", "2026-12-05T04:00:00Z");
        when(persistence.findTask("task_1")).thenReturn(Optional.of(done));

        Map<String, Object> response = service.get("task_1", viewer);

        assertThat(response).containsEntry("state", "COMPLETED")
                .containsEntry("degraded", false)
                .containsEntry("approvalsAvailable", true);
        assertThat((List<?>) response.get("approvals")).hasSize(1);
        assertThat((List<?>) response.get("events")).hasSize(1);
        verifyNoInteractions(gateway);
        verify(streamer, never()).start(any(), any());
    }

    @Test
    void gatewayDownServesProjectionAsDegraded() {
        when(persistence.findTask("task_1")).thenReturn(Optional.of(projection("RUNNING", "2026-12-05T02:05:00Z")));
        when(gateway.getTask("task_1", "tenant_001")).thenThrow(new ResourceAccessException("timeout"));

        Map<String, Object> response = service.get("task_1", viewer);

        assertThat(response).containsEntry("state", "RUNNING")
                .containsEntry("degraded", true)
                .containsEntry("degradedReason", "GATEWAY_UNREACHABLE")
                .containsEntry("approvalsAvailable", false);
        assertThat((List<?>) response.get("approvals")).hasSize(1);
        assertThat((List<?>) response.get("events")).hasSize(1);
        verify(persistence, never()).syncSnapshot(any(), any());
        verify(streamer, never()).start(any(), any());
    }

    @Test
    void newerGatewaySnapshotIsProjectedWithPendingApprovals() {
        TaskProjection local = projection("RUNNING", "2026-12-05T02:05:00Z");
        TaskProjection synced = projection("WAITING_APPROVAL", "2026-12-05T02:10:00Z");
        when(persistence.findTask("task_1")).thenReturn(Optional.of(local), Optional.of(synced));
        Map<String, Object> snapshot = snapshot("WAITING_APPROVAL", "2026-12-05T02:10:00Z");
        when(gateway.getTask("task_1", "tenant_001")).thenReturn(snapshot);
        when(gateway.listTaskApprovals("tenant_001", "task_1")).thenReturn(Map.of("items", List.of(
                Map.of("approvalId", "apr_1", "tool", "WRITE_RESULT", "level", "T3",
                        "reason", "写入结果", "requestedAt", "2026-12-05T02:10:00Z"))));

        Map<String, Object> response = service.get("task_1", viewer);

        assertThat(response).containsEntry("state", "WAITING_APPROVAL")
                .containsEntry("degraded", false)
                .containsEntry("approvalsAvailable", true);
        assertThat((List<?>) response.get("approvals")).hasSize(2);
        verify(persistence).syncSnapshot("task_1", snapshot);
        verify(streamer).start("task_1", "tenant_001");
    }

    @Test
    void localProjectionWinsWhenNewerThanGateway() {
        TaskProjection local = projection("FAILED", "2026-12-05T05:00:00Z");
        when(persistence.findTask("task_1")).thenReturn(Optional.of(local));
        when(gateway.getTask("task_1", "tenant_001")).thenReturn(snapshot("RUNNING", "2026-12-05T04:00:00Z"));
        when(gateway.listTaskApprovals("tenant_001", "task_1")).thenReturn(Map.of("items", List.of()));

        Map<String, Object> response = service.get("task_1", viewer);

        assertThat(response).containsEntry("state", "FAILED").containsEntry("degraded", false);
        verify(persistence, never()).syncSnapshot(any(), any());
    }

    @Test
    void pendingApprovalsFailureDoesNotDegradeTask() {
        when(persistence.findTask("task_1")).thenReturn(Optional.of(projection("RUNNING", "2026-12-05T02:05:00Z")));
        when(gateway.getTask("task_1", "tenant_001")).thenReturn(snapshot("RUNNING", "2026-12-05T02:06:00Z"));
        when(gateway.listTaskApprovals("tenant_001", "task_1")).thenThrow(new ResourceAccessException("timeout"));

        Map<String, Object> response = service.get("task_1", viewer);

        assertThat(response).containsEntry("degraded", false).containsEntry("approvalsAvailable", false);
    }

    @Test
    void unprojectedTaskIsNotFound() {
        when(persistence.findTaskAccess("task_missing")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.get("task_missing", viewer))
                .isInstanceOf(TaskNotFoundException.class);
        verifyNoInteractions(gateway);
    }

    private static TaskProjection projection(String state, String changedAt) {
        return new TaskProjection("task_1", "project_001", "BID_ANALYSIS", "bid-analyst",
                state, Instant.parse(changedAt), true, null, null, 1, 1);
    }

    private static Map<String, Object> snapshot(String state, String changedAt) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("taskId", "task_1");
        snapshot.put("state", state);
        snapshot.put("stateChangedAt", changedAt);
        snapshot.put("approvalRequired", true);
        snapshot.put("toolCallCount", 1);
        return snapshot;
    }

    @SuppressWarnings("unchecked")
    private static TaskMetrics metrics() {
        return new TaskMetrics(new SimpleMeterRegistry());
    }

    private static ObjectProvider<DocumentBridge> emptyProvider() {
        ObjectProvider<DocumentBridge> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(null);
        return provider;
    }
}
