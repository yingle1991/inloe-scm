package com.inloe.poc.bid.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class BidStatusToolTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final BidStatusTool tool = new BidStatusTool(jdbc);

    @Test
    void aggregatesCountsBySection() {
        when(jdbc.queryForList(anyString(),
                eq("tenant_001"), eq("project_001"), eq("tenant_001"), eq("project_001"),
                eq("tenant_001"), eq("project_001"), eq("tenant_001"), eq("project_001")))
                .thenReturn(List.of(
                        Map.of("section", "document", "k", "PARSED", "cnt", 2L),
                        Map.of("section", "document", "k", "STORED", "cnt", 1L),
                        Map.of("section", "clause", "k", "qualification", "cnt", 3L),
                        Map.of("section", "finding", "k", "violated", "cnt", 1L),
                        Map.of("section", "artifact", "k", "report", "cnt", 1L)));

        Map<String, Object> result = tool.execute(
                new BidToolContext("tenant_001", "project_001", "task_001", "viewer"), Map.of());

        assertThat(result).containsEntry("tenantId", "tenant_001").containsEntry("projectId", "project_001");
        assertThat(section(result, "documents")).containsEntry("total", 3L);
        assertThat(section(result, "clauses")).containsEntry("total", 3L);
        assertThat(section(result, "findings")).containsEntry("total", 1L);
        assertThat(section(result, "artifacts")).containsEntry("total", 1L);
        assertThat(by(result, "documents")).containsEntry("PARSED", 2L).containsEntry("STORED", 1L);
        assertThat(by(result, "clauses")).containsEntry("qualification", 3L);
    }

    @Test
    void emptyProjectReturnsZeroTotals() {
        when(jdbc.queryForList(anyString(),
                eq("tenant_001"), eq("project_001"), eq("tenant_001"), eq("project_001"),
                eq("tenant_001"), eq("project_001"), eq("tenant_001"), eq("project_001")))
                .thenReturn(List.of());

        Map<String, Object> result = tool.execute(
                new BidToolContext("tenant_001", "project_001", null, "viewer"), Map.of());

        assertThat(section(result, "documents")).containsEntry("total", 0L);
        assertThat(section(result, "findings")).containsEntry("total", 0L);
    }

    @Test
    void requiresProjectBinding() {
        assertThatThrownBy(() -> tool.execute(
                new BidToolContext("tenant_001", null, "task_001", "viewer"), Map.of()))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.PARAM_INVALID));
    }

    @Test
    void exposesT1SpecWithoutParams() {
        assertThat(tool.spec().name()).isEqualTo("inloe_bid_status");
        assertThat(tool.spec().level()).isEqualTo(BidToolLevel.T1);
        assertThat(tool.spec().params()).isEmpty();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> section(Map<String, Object> result, String name) {
        return (Map<String, Object>) result.get(name);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Long> by(Map<String, Object> result, String name) {
        return (Map<String, Long>) section(result, name).get("by");
    }
}
