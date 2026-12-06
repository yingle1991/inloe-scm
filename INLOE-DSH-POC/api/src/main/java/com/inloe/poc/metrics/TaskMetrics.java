package com.inloe.poc.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Locale;
import org.springframework.stereotype.Component;

/**
 * 业务指标（W5）：任务创建/终态、结果导出、审批决策与审计导出，统一打 tag 便于 Prometheus 聚合。
 */
@Component
public class TaskMetrics {

    static final String TASKS_CREATED = "inloe_tasks_created_total";
    static final String TASKS_TERMINAL = "inloe_tasks_terminal_total";
    static final String RESULT_EXPORTS = "inloe_result_exports_total";
    static final String APPROVALS = "inloe_approvals_total";
    static final String AUDIT_EXPORTS = "inloe_audit_exports_total";
    static final String AUDIT_EXPORT_ROWS = "inloe_audit_export_rows";

    private final MeterRegistry registry;

    public TaskMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    public void taskCreated(String taskType) {
        counter(TASKS_CREATED, "taskType", tag(taskType, "unknown"));
    }

    public void taskCompleted(String state) {
        counter(TASKS_TERMINAL, "state", tag(state, "UNKNOWN"));
    }

    public void resultExported() {
        counter(RESULT_EXPORTS);
    }

    public void approvalResolved(String decision) {
        counter(APPROVALS, "decision", tag(decision, "unknown").toLowerCase(Locale.ROOT));
    }

    public void auditExported(int rows) {
        counter(AUDIT_EXPORTS);
        if (rows > 0) {
            Counter rowsCounter = Counter.builder(AUDIT_EXPORT_ROWS)
                    .description("审计导出行数累计")
                    .register(registry);
            rowsCounter.increment(rows);
        }
    }

    private void counter(String name, String... tags) {
        Counter counter = Counter.builder(name).tags(tags).register(registry);
        counter.increment();
    }

    private static String tag(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }
}
