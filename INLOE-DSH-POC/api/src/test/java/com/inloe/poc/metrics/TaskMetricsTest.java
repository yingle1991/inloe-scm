package com.inloe.poc.metrics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * W5 业务指标：计数器命名、tag 与 null 安全。
 */
class TaskMetricsTest {

    private SimpleMeterRegistry registry;
    private TaskMetrics metrics;

    @BeforeEach
    void setUp() {
        registry = new SimpleMeterRegistry();
        metrics = new TaskMetrics(registry);
    }

    @Test
    void countsTaskCreatedByType() {
        metrics.taskCreated("bid-review");
        metrics.taskCreated("bid-review");
        metrics.taskCreated("tender-analysis");

        assertThat(counter(TaskMetrics.TASKS_CREATED, "taskType", "bid-review")).isEqualTo(2.0);
        assertThat(counter(TaskMetrics.TASKS_CREATED, "taskType", "tender-analysis")).isEqualTo(1.0);
    }

    @Test
    void countsTerminalStatesAndExports() {
        metrics.taskCompleted("COMPLETED");
        metrics.taskCompleted("FAILED");
        metrics.taskCompleted("FAILED");
        metrics.resultExported();
        metrics.resultExported();

        assertThat(counter(TaskMetrics.TASKS_TERMINAL, "state", "COMPLETED")).isEqualTo(1.0);
        assertThat(counter(TaskMetrics.TASKS_TERMINAL, "state", "FAILED")).isEqualTo(2.0);
        assertThat(registry.get(TaskMetrics.RESULT_EXPORTS).counter().count()).isEqualTo(2.0);
    }

    @Test
    void countsApprovalDecisionsLowercased() {
        metrics.approvalResolved("APPROVE");
        metrics.approvalResolved("reject");
        metrics.approvalResolved(" approve ");

        assertThat(counter(TaskMetrics.APPROVALS, "decision", "approve")).isEqualTo(2.0);
        assertThat(counter(TaskMetrics.APPROVALS, "decision", "reject")).isEqualTo(1.0);
    }

    @Test
    void sumsAuditExportRows() {
        metrics.auditExported(3);
        metrics.auditExported(7);

        assertThat(registry.get(TaskMetrics.AUDIT_EXPORTS).counter().count()).isEqualTo(2.0);
        assertThat(registry.get(TaskMetrics.AUDIT_EXPORT_ROWS).counter().count()).isEqualTo(10.0);
    }

    @Test
    void nullAndBlankInputsAreSafe() {
        assertThatCode(() -> {
            metrics.taskCreated(null);
            metrics.taskCompleted(" ");
            metrics.approvalResolved(null);
            metrics.auditExported(0);
            metrics.auditExported(-5);
        }).doesNotThrowAnyException();

        assertThat(counter(TaskMetrics.TASKS_CREATED, "taskType", "unknown")).isEqualTo(1.0);
        assertThat(counter(TaskMetrics.TASKS_TERMINAL, "state", "UNKNOWN")).isEqualTo(1.0);
        assertThat(counter(TaskMetrics.APPROVALS, "decision", "unknown")).isEqualTo(1.0);
        assertThat(registry.get(TaskMetrics.AUDIT_EXPORTS).counter().count()).isEqualTo(2.0);
        assertThat(registry.find(TaskMetrics.AUDIT_EXPORT_ROWS).counter()).isNull();
    }

    private double counter(String name, String tagKey, String tagValue) {
        Counter found = registry.get(name).tag(tagKey, tagValue).counter();
        return found.count();
    }
}
