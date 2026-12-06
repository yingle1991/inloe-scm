package com.inloe.poc.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.auth.TaskAccessGuard;
import com.inloe.poc.files.DocumentBridge;
import com.inloe.poc.gateway.AgentGatewayClient;
import com.inloe.poc.persistence.TaskEventStreamer;
import com.inloe.poc.persistence.TaskPage;
import com.inloe.poc.persistence.TaskPersistence;
import com.inloe.poc.persistence.TaskQuery;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import com.inloe.poc.metrics.TaskMetrics;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.access.AccessDeniedException;

class TaskServiceListTest {

    private TaskPersistence persistence;
    private TaskService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        persistence = mock(TaskPersistence.class);
        when(persistence.queryTasks(any())).thenReturn(new TaskPage(List.of(), 1, 20, 0, false));
        ObjectProvider<DocumentBridge> bridge = mock(ObjectProvider.class);
        when(bridge.getIfAvailable()).thenReturn(null);
        service = new TaskService(
                mock(AgentGatewayClient.class),
                persistence,
                mock(TaskEventStreamer.class),
                mock(TaskAccessGuard.class),
                bridge,
                new TaskMetrics(new SimpleMeterRegistry()),
                null);
    }

    @Test
    void adminCanFilterAcrossProjects() {
        service.list(request("project_002"), user("usr_admin", "ADMIN", null));
        TaskQuery query = captured();
        assertEquals("tenant_001", query.tenantId());
        assertEquals("project_002", query.projectId());
        assertNull(query.createdBy());
    }

    @Test
    void approverIsPinnedToOwnProject() {
        service.list(request(null), user("usr_approver", "APPROVER", "project_001"));
        TaskQuery query = captured();
        assertEquals("project_001", query.projectId());
        assertNull(query.createdBy());
    }

    @Test
    void submitterIsPinnedToOwnProjectAndOwnTasks() {
        service.list(request(null), user("usr_submitter", "SUBMITTER", "project_001"));
        TaskQuery query = captured();
        assertEquals("project_001", query.projectId());
        assertEquals("usr_submitter", query.createdBy());
    }

    @Test
    void approverWithoutProjectIsRejected() {
        assertThrows(AccessDeniedException.class,
                () -> service.list(request(null), user("usr_approver", "APPROVER", null)));
    }

    @Test
    void nonAdminCannotQueryOtherProject() {
        assertThrows(AccessDeniedException.class,
                () -> service.list(request("project_002"), user("usr_approver", "APPROVER", "project_001")));
        assertThrows(AccessDeniedException.class,
                () -> service.list(request("project_002"), user("usr_submitter", "SUBMITTER", "project_001")));
    }

    @Test
    void forwardsFiltersAndPaging() {
        service.list(new TaskListRequest(
                "project_001", List.of("FAILED"), LocalDate.of(2026, 12, 1),
                LocalDate.of(2026, 12, 5), "task_1", 3, 40), user("usr_approver", "APPROVER", "project_001"));
        TaskQuery query = captured();
        assertEquals(List.of("FAILED"), query.states());
        assertEquals(LocalDate.of(2026, 12, 1), query.from());
        assertEquals(LocalDate.of(2026, 12, 5), query.to());
        assertEquals("task_1", query.taskIdPrefix());
        assertEquals(3, query.page());
        assertEquals(40, query.size());
        assertEquals(80, query.offset());
    }

    private TaskQuery captured() {
        ArgumentCaptor<TaskQuery> captor = ArgumentCaptor.forClass(TaskQuery.class);
        verify(persistence).queryTasks(captor.capture());
        return captor.getValue();
    }

    private static TaskListRequest request(String projectId) {
        return new TaskListRequest(projectId, List.of(), null, null, null, 1, 20);
    }

    private static PilotUserPrincipal user(String userId, String role, String projectId) {
        return new PilotUserPrincipal(
                userId, userId, "hash", userId, "tenant_001", projectId, role, true, (Instant) null);
    }
}
