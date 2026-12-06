package com.inloe.poc.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.persistence.AuditQuery;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

class AuditQueryParserTest {

    @Test
    void adminDefaultsToTenantWidePageOne() {
        AuditQuery query = AuditQueryParser.parse(null, null, null, null, null, null, null, user("ADMIN"));

        assertThat(query.tenantId()).isEqualTo("tenant_001");
        assertThat(query.actor()).isNull();
        assertThat(query.action()).isNull();
        assertThat(query.object()).isNull();
        assertThat(query.page()).isEqualTo(1);
        assertThat(query.size()).isEqualTo(20);
    }

    @Test
    void adminKeepsFiltersAndNormalizesAction() {
        AuditQuery query = AuditQueryParser.parse(
                2, 50, "usr_approver", "task_created", "task_1", "2026-12-01", "2026-12-05", user("ADMIN"));

        assertThat(query.actor()).isEqualTo("usr_approver");
        assertThat(query.action()).isEqualTo("TASK_CREATED");
        assertThat(query.object()).isEqualTo("task_1");
        assertThat(query.from()).isEqualTo(LocalDate.of(2026, 12, 1));
        assertThat(query.to()).isEqualTo(LocalDate.of(2026, 12, 5));
        assertThat(query.offset()).isEqualTo(50);
    }

    @Test
    void nonAdminIsForcedToSelfAndCannotQueryOthers() {
        assertThat(AuditQueryParser.parse(null, null, null, null, null, null, null, user("SUBMITTER")).actor())
                .isEqualTo("usr_submitter");
        assertThat(AuditQueryParser.parse(null, null, "usr_submitter", null, null, null, null, user("APPROVER")).actor())
                .isEqualTo("usr_submitter");

        assertThatThrownBy(() -> AuditQueryParser.parse(
                null, null, "usr_other", null, null, null, null, user("SUBMITTER")))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void rejectsInvalidPagingAndFilters() {
        assertInvalid(() -> AuditQueryParser.parse(0, null, null, null, null, null, null, user("ADMIN")));
        assertInvalid(() -> AuditQueryParser.parse(null, 101, null, null, null, null, null, user("ADMIN")));
        assertInvalid(() -> AuditQueryParser.parse(null, null, "bad actor!", null, null, null, null, user("ADMIN")));
        assertInvalid(() -> AuditQueryParser.parse(null, null, null, "task-created", null, null, null, user("ADMIN")));
        assertInvalid(() -> AuditQueryParser.parse(null, null, null, null, "task 1", null, null, user("ADMIN")));
        assertInvalid(() -> AuditQueryParser.parse(
                null, null, null, null, null, "2026-13-01", null, user("ADMIN")));
        assertInvalid(() -> AuditQueryParser.parse(
                null, null, null, null, null, "2026-12-05", "2026-12-01", user("ADMIN")));
    }

    @Test
    void exportFixedsToFirstPageWithMaxRows() {
        AuditQuery query = AuditQueryParser.parseExport(
                "usr_approver", "task_created", "task_1", "2026-12-01", "2026-12-05", user("ADMIN"));

        assertThat(query.page()).isEqualTo(1);
        assertThat(query.size()).isEqualTo(10000);
        assertThat(query.offset()).isZero();
        assertThat(query.actor()).isEqualTo("usr_approver");
        assertThat(query.action()).isEqualTo("TASK_CREATED");
        assertThat(query.object()).isEqualTo("task_1");
        assertThat(query.from()).isEqualTo(LocalDate.of(2026, 12, 1));
        assertThat(query.to()).isEqualTo(LocalDate.of(2026, 12, 5));
    }

    @Test
    void exportDeniedForNonAdmin() {
        assertThatThrownBy(() -> AuditQueryParser.parseExport(
                null, null, null, null, null, user("SUBMITTER")))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessage("仅管理员可导出审计");
    }

    @Test
    void exportStillRejectsInvalidFilters() {
        assertInvalid(() -> AuditQueryParser.parseExport(
                "bad actor!", null, null, null, null, user("ADMIN")));
        assertInvalid(() -> AuditQueryParser.parseExport(
                null, "task-created", null, null, null, user("ADMIN")));
        assertInvalid(() -> AuditQueryParser.parseExport(
                null, null, null, "2026-13-01", null, user("ADMIN")));
        assertInvalid(() -> AuditQueryParser.parseExport(
                null, null, null, "2026-12-05", "2026-12-01", user("ADMIN")));
    }

    private static void assertInvalid(Runnable action) {
        assertThatThrownBy(action::run)
                .isInstanceOf(AuditQueryParser.InvalidQueryException.class);
    }

    private static PilotUserPrincipal user(String role) {
        String userId = "ADMIN".equals(role) ? "usr_admin" : "usr_submitter";
        return new PilotUserPrincipal(
                userId, userId, "hash", userId, "tenant_001", "project_001", role, true, null);
    }
}
