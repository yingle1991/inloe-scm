package com.inloe.poc.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.auth.TaskAccessGuard;
import com.inloe.poc.files.DocumentBridge;
import com.inloe.poc.gateway.AgentGatewayClient;
import com.inloe.poc.persistence.TaskEventStreamer;
import com.inloe.poc.persistence.TaskPersistence;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import com.inloe.poc.metrics.TaskMetrics;
import org.springframework.beans.factory.ObjectProvider;

class TaskServiceAuditTest {

    private final AgentGatewayClient gateway = mock(AgentGatewayClient.class);
    private final TaskPersistence persistence = mock(TaskPersistence.class);
    private final TaskEventStreamer streamer = mock(TaskEventStreamer.class);
    private final TaskAccessGuard guard = mock(TaskAccessGuard.class);
    private final TaskService service = new TaskService(
            gateway, persistence, streamer, guard, emptyProvider(), metrics(), null);

    @Test
    void cancelAuditCarriesSuccessResult() {
        when(gateway.cancel("task_1", "tenant_001")).thenReturn(Map.of("state", "CANCELLED"));

        service.cancel("task_1", submitter());

        ArgumentCaptor<Map<String, Object>> detail = mapCaptor();
        verify(persistence).recordAudit(
                eq("tenant_001"), eq("usr_submitter"), eq("HUMAN"), eq("TASK_CANCELLED"), eq("task_1"),
                detail.capture());
        assertThat(detail.getValue()).containsEntry("result", "SUCCESS");
        verify(guard).requireCancel("task_1", submitter());
    }

    @SuppressWarnings("unchecked")
    private static ArgumentCaptor<Map<String, Object>> mapCaptor() {
        return ArgumentCaptor.forClass((Class<Map<String, Object>>) (Class<?>) Map.class);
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

    private static PilotUserPrincipal submitter() {
        return new PilotUserPrincipal(
                "usr_submitter", "submitter1", "hash", "提交人", "tenant_001", "project_001",
                "SUBMITTER", true, null);
    }
}
