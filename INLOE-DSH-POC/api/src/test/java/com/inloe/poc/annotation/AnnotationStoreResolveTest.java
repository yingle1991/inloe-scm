package com.inloe.poc.annotation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.invocation.InvocationOnMock;
import org.springframework.jdbc.core.JdbcTemplate;

class AnnotationStoreResolveTest {

    private static final String TENANT = "tenant_001";

    private final List<String> executedSql = new ArrayList<>();
    private AnnotationStore store;

    @BeforeEach
    void setUp() {
        executedSql.clear();
        JdbcTemplate jdbc = mock(JdbcTemplate.class, this::mockInvocation);
        store = new AnnotationStore(jdbc, new ObjectMapper());
    }

    private Object mockInvocation(InvocationOnMock invocation) {
        String method = invocation.getMethod().getName();
        String sql = invocation.getArgument(0);
        if ("query".equals(method)) {
            executedSql.add(sql);
            return queryResult(sql, invocation.getArguments());
        }
        if ("queryForObject".equals(method)) {
            if (sql.contains("snapshot_json")) {
                return "[{\"itemId\":\"it_1\",\"content\":\"条款\"}]";
            }
            Object type = invocation.getArgument(1);
            return type == Long.class ? 0L : 0;
        }
        if ("update".equals(method)) {
            return 1;
        }
        throw new AssertionError("unexpected jdbc method: " + method);
    }

    private Object queryResult(String sql, Object[] arguments) {
        String body = Arrays.deepToString(arguments);
        if (sql.contains("bid_annotation_project_binding b")) {
            return List.of(profile("ann_project", "PROJECT"));
        }
        if (sql.contains("min_amount <= ?")) {
            return List.of(profile("ann_range", "ENTERPRISE"));
        }
        if (sql.contains("is_default = 1")) {
            return List.of(profile("ann_default", "ENTERPRISE"));
        }
        if (sql.contains("FROM bid_annotation_profile WHERE profile_id = ?")) {
            return List.of(profile("ann_explicit", "ENTERPRISE"));
        }
        if (sql.contains("bid_annotation_version v")) {
            return List.of(Map.of("versionId", "ver_1", "version", 1));
        }
        throw new AssertionError("unexpected query: " + sql + " args=" + body);
    }

    private Map<String, Object> profile(String id, String scope) {
        return Map.of("profileId", id, "status", "ACTIVE", "scopeLevel", scope,
                "currentVersionId", "ver_1");
    }

    private Map<String, Object> resolve(String projectId, String explicitProfileId, BigDecimal amount) {
        return store.resolveForTask(TENANT, projectId, explicitProfileId, null, amount);
    }

    @Test
    void explicitProfileWinsOverBindingAndRange() {
        Map<String, Object> snapshot = resolve("proj_1", "ann_explicit", new BigDecimal("800000"));
        assertThat(snapshot).containsEntry("profileId", "ann_explicit")
                .containsEntry("matchedBy", "EXPLICIT");
        assertThat(executedSql).noneMatch(sql -> sql.contains("project_binding"));
        assertThat(executedSql).noneMatch(sql -> sql.contains("min_amount <= ?"));
    }

    @Test
    void projectBindingWinsOverRangeAndDefault() {
        Map<String, Object> snapshot = resolve("proj_1", null, new BigDecimal("800000"));
        assertThat(snapshot).containsEntry("profileId", "ann_project")
                .containsEntry("matchedBy", "PROJECT");
        assertThat(executedSql).noneMatch(sql -> sql.contains("min_amount <= ?"));
    }

    @Test
    void rangeProfileUsedWhenNoBindingAndAmountPresent() {
        Map<String, Object> snapshot = resolve(null, null, new BigDecimal("800000"));
        assertThat(snapshot).containsEntry("profileId", "ann_range")
                .containsEntry("matchedBy", "ENTERPRISE_RANGE");
    }

    @Test
    void defaultUsedWhenAmountMissingAndSkipsRange() {
        Map<String, Object> snapshot = resolve(null, null, null);
        assertThat(snapshot).containsEntry("profileId", "ann_default")
                .containsEntry("matchedBy", "DEFAULT");
        assertThat(executedSql).noneMatch(sql -> sql.contains("min_amount <= ?"));
    }

    @Test
    void fiveTiersAreLeftClosedRightOpen() {
        assertThat(AnnotationStore.amountInRange(new BigDecimal("499999.99"),
                null, new BigDecimal("500000"))).isTrue();
        assertThat(AnnotationStore.amountInRange(new BigDecimal("500000"),
                null, new BigDecimal("500000"))).isFalse();

        assertThat(AnnotationStore.amountInRange(new BigDecimal("500000"),
                new BigDecimal("500000"), new BigDecimal("2000000"))).isTrue();
        assertThat(AnnotationStore.amountInRange(new BigDecimal("2000000"),
                new BigDecimal("500000"), new BigDecimal("2000000"))).isFalse();

        assertThat(AnnotationStore.amountInRange(new BigDecimal("2000000"),
                new BigDecimal("2000000"), new BigDecimal("10000000"))).isTrue();
        assertThat(AnnotationStore.amountInRange(new BigDecimal("10000000"),
                new BigDecimal("2000000"), new BigDecimal("10000000"))).isFalse();

        assertThat(AnnotationStore.amountInRange(new BigDecimal("10000000"),
                new BigDecimal("10000000"), new BigDecimal("50000000"))).isTrue();
        assertThat(AnnotationStore.amountInRange(new BigDecimal("49999999.99"),
                new BigDecimal("10000000"), new BigDecimal("50000000"))).isTrue();
        assertThat(AnnotationStore.amountInRange(new BigDecimal("50000000"),
                new BigDecimal("10000000"), new BigDecimal("50000000"))).isFalse();

        assertThat(AnnotationStore.amountInRange(new BigDecimal("50000000"),
                new BigDecimal("50000000"), null)).isTrue();
        assertThat(AnnotationStore.amountInRange(null,
                new BigDecimal("50000000"), null)).isFalse();
    }
}
