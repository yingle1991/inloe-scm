package com.inloe.poc.org;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.inloe.poc.auth.PilotUserPrincipal;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class OrgScopeServiceTest {

    private OrgRepository orgs;
    private OrgScopeService service;

    @BeforeEach
    void setUp() {
        orgs = mock(OrgRepository.class);
        service = new OrgScopeService(orgs);
    }

    @Test
    void adminSeesWholeTenantWithoutQueries() {
        OrgScope scope = service.scopeFor(user("ADMIN", null));

        assertThat(scope.all()).isTrue();
        assertThat(scope.filter()).isNull();
        verifyNoInteractions(orgs);
    }

    @Test
    void userScopeIsPrimarySubtreePlusGrantedSubtrees() {
        when(orgs.subtreeIds("tenant_001", "org_a")).thenReturn(List.of("org_a", "org_a1"));
        when(orgs.grantedOrgIds("usr_1")).thenReturn(List.of("org_b"));
        when(orgs.subtreeIds("tenant_001", "org_b")).thenReturn(List.of("org_b"));

        OrgScope scope = service.scopeFor(user("ANALYST", "org_a"));

        assertThat(scope.all()).isFalse();
        assertThat(scope.orgIds()).containsExactlyInAnyOrder("org_a", "org_a1", "org_b");
        assertThat(scope.canSee("org_a1")).isTrue();
        assertThat(scope.canSee("org_b")).isTrue();
        assertThat(scope.canSee("org_c")).isFalse();
    }

    @Test
    void userWithoutOrgFallsBackToTenantRoot() {
        when(orgs.ensureRoot("tenant_001")).thenReturn("org_root");
        when(orgs.subtreeIds("tenant_001", "org_root")).thenReturn(List.of("org_root", "org_child"));
        when(orgs.grantedOrgIds("usr_1")).thenReturn(List.of());

        OrgScope scope = service.scopeFor(user("SUBMITTER", null));

        assertThat(service.primaryOrgId(user("SUBMITTER", null))).isEqualTo("org_root");
        assertThat(scope.orgIds()).containsExactlyInAnyOrder("org_root", "org_child");
        assertThat(service.canSeeData(user("SUBMITTER", null), null)).isTrue();
    }

    @Test
    void dataWithoutOrgUsesRootAndOutsideOrgIsDenied() {
        when(orgs.ensureRoot("tenant_001")).thenReturn("org_root");
        when(orgs.subtreeIds("tenant_001", "org_child")).thenReturn(List.of("org_child"));
        when(orgs.grantedOrgIds("usr_1")).thenReturn(List.of());

        assertThat(service.canSeeData(user("APPROVER", "org_child"), "org_child")).isTrue();
        assertThat(service.canSeeData(user("APPROVER", "org_child"), "org_other")).isFalse();
    }

    private static PilotUserPrincipal user(String role, String orgId) {
        return new PilotUserPrincipal("usr_1", "tester", "hash", "测试用户", "tenant_001",
                "project_001", role, true, null, orgId);
    }
}
