package com.inloe.poc.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.auth.TaskAccessGuard;
import com.inloe.poc.files.DocumentBridge;
import com.inloe.poc.gateway.AgentGatewayClient;
import com.inloe.poc.persistence.TaskAccess;
import com.inloe.poc.persistence.TaskEventStreamer;
import com.inloe.poc.persistence.TaskPersistence;
import com.inloe.poc.persistence.TaskProjection;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import com.inloe.poc.metrics.TaskMetrics;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.access.AccessDeniedException;

class TaskServiceResultExportTest {

    private final AgentGatewayClient gateway = mock(AgentGatewayClient.class);
    private final TaskPersistence persistence = mock(TaskPersistence.class);
    private final TaskEventStreamer streamer = mock(TaskEventStreamer.class);
    private final TaskAccessGuard guard = mock(TaskAccessGuard.class);
    private final TaskService service = new TaskService(
            gateway, persistence, streamer, guard, emptyProvider(), metrics(), null);

    private final TaskAccess access = new TaskAccess("tenant_001", "project_001", "usr_submitter");
    private final PilotUserPrincipal viewer = new PilotUserPrincipal(
            "usr_submitter", "submitter1", "hash", "提交人", "tenant_001", "project_001",
            "SUBMITTER", true, null);

    @BeforeEach
    void setUp() {
        when(persistence.findTaskAccess("task_1")).thenReturn(Optional.of(access));
    }

    @Test
    void exportsCompletedResultAndWritesAudit() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schemaVersion", "tender-analysis/v1");
        result.put("summary", "解析完成");
        when(persistence.findTask("task_1")).thenReturn(Optional.of(projection("COMPLETED", result, 1)));

        ResultExport export = service.exportResult("task_1", viewer);

        assertThat(export.taskId()).isEqualTo("task_1");
        assertThat(export.schemaVersion()).isEqualTo(1);
        assertThat(export.body()).containsEntry("summary", "解析完成");
        verify(guard).requireView(access, viewer);
        verify(persistence).recordAudit(
                org.mockito.ArgumentMatchers.eq("tenant_001"),
                org.mockito.ArgumentMatchers.eq("usr_submitter"),
                org.mockito.ArgumentMatchers.eq("HUMAN"),
                org.mockito.ArgumentMatchers.eq("TASK_RESULT_EXPORTED"),
                org.mockito.ArgumentMatchers.eq("task_1"),
                org.mockito.ArgumentMatchers.argThat(detail ->
                        "SUCCESS".equals(detail.get("result")) && !detail.containsKey("summary")));
    }

    @Test
    void runningTaskIsNotReady() {
        when(persistence.findTask("task_1")).thenReturn(Optional.of(projection("RUNNING", Map.of(), 1)));

        assertThatThrownBy(() -> service.exportResult("task_1", viewer))
                .isInstanceOf(ResultNotReadyException.class)
                .hasMessageContaining("task_1");
        verify(persistence, never()).recordAudit(anyString(), anyString(), anyString(), anyString(), anyString(), any());
    }

    @Test
    void failedTaskHasNoResultEvenIfPayloadExists() {
        when(persistence.findTask("task_1"))
                .thenReturn(Optional.of(projection("FAILED", Map.of("status", "failed"), 1)));

        assertThatThrownBy(() -> service.exportResult("task_1", viewer))
                .isInstanceOf(ResultNotFoundException.class);
    }

    @Test
    void completedWithoutResultIsNotFound() {
        when(persistence.findTask("task_1")).thenReturn(Optional.of(projection("COMPLETED", null, 1)));

        assertThatThrownBy(() -> service.exportResult("task_1", viewer))
                .isInstanceOf(ResultNotFoundException.class);
    }

    @Test
    void unprojectedTaskIsNotFound() {
        when(persistence.findTaskAccess("task_x")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.exportResult("task_x", viewer))
                .isInstanceOf(TaskNotFoundException.class);
        verifyNoInteractions(guard);
    }

    @Test
    void deniedViewBlocksExport() {
        doThrow(new AccessDeniedException("无权访问该任务"))
                .when(guard).requireView(access, viewer);
        when(persistence.findTask("task_1")).thenReturn(Optional.of(projection("COMPLETED", Map.of("summary", "x"), 1)));

        assertThatThrownBy(() -> service.exportResult("task_1", viewer))
                .isInstanceOf(AccessDeniedException.class);
        verify(persistence, never()).recordAudit(anyString(), anyString(), anyString(), anyString(), anyString(), any());
    }

    @Test
    void exportsCoverageCsvWithAudit() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schemaVersion", "tender-analysis/v1.1");
        result.put("checklist", Map.of(
                "profileId", "ann_group",
                "version", 1,
                "findings", java.util.List.of(
                        Map.of("itemId", "ani_1", "group", "合规", "clause", "1.1",
                                "content", "保证金,超限", "consequence", "否决", "verdict", "hit",
                                "note", "按 2%", "evidence", Map.of("section", "1.1", "quote", "2%")),
                        Map.of("itemId", "ani_2", "group", "完整性", "clause", "2.3",
                                "content", "未约定退还期限", "verdict", "miss",
                                "note", "原文缺失", "evidence", Map.of()))));
        when(persistence.findTask("task_1")).thenReturn(Optional.of(projection("COMPLETED", result, 2)));

        CoverageExport export = service.exportCoverage("task_1", viewer);

        assertThat(export.rows()).isEqualTo(2);
        String csv = new String(export.body(), java.nio.charset.StandardCharsets.UTF_8);
        assertThat(csv).startsWith("\ufeff任务ID,清单标识,清单版本");
        assertThat(csv).contains("task_1,ann_group,1,ani_1,合规,1.1,\"保证金,超限\"");
        assertThat(csv).contains("未命中");
        verify(guard).requireView(access, viewer);
        verify(persistence).recordAudit(
                org.mockito.ArgumentMatchers.eq("tenant_001"),
                org.mockito.ArgumentMatchers.eq("usr_submitter"),
                org.mockito.ArgumentMatchers.eq("HUMAN"),
                org.mockito.ArgumentMatchers.eq("TASK_RESULT_EXPORTED"),
                org.mockito.ArgumentMatchers.eq("task_1"),
                org.mockito.ArgumentMatchers.argThat(detail ->
                        "COVERAGE_CSV".equals(detail.get("format"))
                                && Integer.valueOf(2).equals(detail.get("rows"))
                                && !detail.containsKey("findings")));
    }

    @Test
    void coverageWithoutChecklistIsNotFound() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schemaVersion", "tender-analysis/v1");
        result.put("summary", "无清单任务");
        when(persistence.findTask("task_1")).thenReturn(Optional.of(projection("COMPLETED", result, 1)));

        assertThatThrownBy(() -> service.exportCoverage("task_1", viewer))
                .isInstanceOf(CoverageNotFoundException.class)
                .hasMessageContaining("task_1");
        verify(persistence, never()).recordAudit(anyString(), anyString(), anyString(), anyString(), anyString(), any());
    }

    @Test
    void coverageForRunningTaskIsNotReady() {
        when(persistence.findTask("task_1")).thenReturn(Optional.of(projection("RUNNING", Map.of(), 1)));

        assertThatThrownBy(() -> service.exportCoverage("task_1", viewer))
                .isInstanceOf(ResultNotReadyException.class);
    }

    private static TaskProjection projection(String state, Map<String, Object> result, int schemaVersion) {
        return new TaskProjection("task_1", "project_001", "BID_ANALYSIS", "bid-analyst",
                state, Instant.parse("2026-12-05T04:00:00Z"), true, null, result, 1, schemaVersion);
    }

    private static TaskMetrics metrics() {
        return new TaskMetrics(new SimpleMeterRegistry());
    }

    private static ObjectProvider<DocumentBridge> emptyProvider() {
        return new ObjectProvider<>() {
            @Override
            public DocumentBridge getObject(Object... args) {
                return null;
            }

            @Override
            public DocumentBridge getIfAvailable() {
                return null;
            }

            @Override
            public DocumentBridge getIfUnique() {
                return null;
            }

            @Override
            public DocumentBridge getObject() {
                return null;
            }
        };
    }
}
