package com.inloe.poc.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.inloe.poc.auth.PilotUserPrincipal;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

class ApprovalQueryParserTest {

    @Test
    void adminMayQueryAnyProjectOrAll() {
        ApprovalQuery all = ApprovalQueryParser.parse(null, null, null, user("ADMIN", null));
        assertThat(all.tenantId()).isEqualTo("tenant_001");
        assertThat(all.projectId()).isNull();
        assertThat(all.excludeCreator()).isNull();
        assertThat(all.limit()).isEqualTo(20);

        ApprovalQuery scoped = ApprovalQueryParser.parse(50, "project_002", null, user("ADMIN", null));
        assertThat(scoped.projectId()).isEqualTo("project_002");
        assertThat(scoped.limit()).isEqualTo(50);
    }

    @Test
    void approverKeepsOptionalProjectFilterAndExcludesSelf() {
        ApprovalQuery query = ApprovalQueryParser.parse(null, null, null, user("APPROVER", "project_001"));
        assertThat(query.projectId()).isNull();
        assertThat(query.excludeCreator()).isEqualTo("usr_approver");

        assertThat(ApprovalQueryParser.parse(null, "project_001", null, user("APPROVER", "project_001")).projectId())
                .isEqualTo("project_001");

        // 项目只是过滤条件，不再作为审批人的访问边界
        assertThat(ApprovalQueryParser.parse(null, "project_002", null, user("APPROVER", "project_001")).projectId())
                .isEqualTo("project_002");
    }

    @Test
    void submitterDeniedButUnboundApproverAllowed() {
        assertThatThrownBy(() -> ApprovalQueryParser.parse(null, null, null, user("SUBMITTER", "project_001")))
                .isInstanceOf(AccessDeniedException.class);
        ApprovalQuery query = ApprovalQueryParser.parse(null, null, null, user("APPROVER", null));
        assertThat(query.tenantId()).isEqualTo("tenant_001");
        assertThat(query.excludeCreator()).isEqualTo("usr_approver");
    }

    @Test
    void rejectsInvalidLimitProjectAndCursor() {
        assertInvalid(() -> ApprovalQueryParser.parse(0, null, null, user("ADMIN", null)));
        assertInvalid(() -> ApprovalQueryParser.parse(101, null, null, user("ADMIN", null)));
        assertInvalid(() -> ApprovalQueryParser.parse(null, "bad project", null, user("ADMIN", null)));
        assertInvalid(() -> ApprovalQueryParser.parse(null, null, "not a cursor", user("ADMIN", null)));
    }

    @Test
    void acceptsGatewayCursor() {
        ApprovalQuery query = ApprovalQueryParser.parse(
                null, null, "2026-12-05T01:00:00.000Z|apr_1", user("ADMIN", null));
        assertThat(query.cursor()).isEqualTo("2026-12-05T01:00:00.000Z|apr_1");
    }

    private static void assertInvalid(Runnable action) {
        assertThatThrownBy(action::run).isInstanceOf(ApprovalQueryParser.InvalidQueryException.class);
    }

    private static PilotUserPrincipal user(String role, String projectId) {
        return new PilotUserPrincipal(
                "usr_" + role.toLowerCase(), role.toLowerCase() + "1", "hash", role,
                "tenant_001", projectId, role, true, null);
    }
}
