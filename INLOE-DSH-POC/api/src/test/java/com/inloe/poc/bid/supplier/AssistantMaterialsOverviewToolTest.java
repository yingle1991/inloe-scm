package com.inloe.poc.bid.supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.inloe.poc.auth.AuthRepository;
import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.bid.tools.BidToolContext;
import com.inloe.poc.bid.tools.BidToolException;
import java.time.LocalDate;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class AssistantMaterialsOverviewToolTest {

    private final AuthRepository users = mock(AuthRepository.class);
    private final SupplierMaterialService materials = mock(SupplierMaterialService.class);
    private final AssistantMaterialsOverviewTool tool = new AssistantMaterialsOverviewTool(users, materials);

    @Test
    void supplierUsesBoundEnterpriseSubject() {
        PilotUserPrincipal supplier = principal("SUPPLIER", "tenant_001", "org_1", null, "盾石信息");
        when(users.findById("tenant_001", "usr_supplier")).thenReturn(Optional.of(supplier));
        when(materials.view(eq("tenant_001"), eq("盾石信息"), any(LocalDate.class)))
                .thenReturn(Map.of("summary", Map.of("total", 2), "materials", java.util.List.of()));

        Map<String, Object> out = tool.execute(context("tenant_001", "usr_supplier"), Map.of());

        assertThat(out).containsEntry("enterprise", "盾石信息").containsKey("summary");
        verify(materials).view(eq("tenant_001"), eq("盾石信息"), any(LocalDate.class));
    }

    @Test
    void adminFallsBackToOrganization() {
        PilotUserPrincipal admin = principal("ADMIN", "tenant_001", "org_1", null, null);
        when(users.findById("tenant_001", "usr_admin")).thenReturn(Optional.of(admin));
        when(materials.view(eq("tenant_001"), eq("org_1"), any(LocalDate.class)))
                .thenReturn(Map.of("summary", Map.of()));

        Map<String, Object> out = tool.execute(context("tenant_001", "usr_admin"), Map.of());

        assertThat(out).containsEntry("enterprise", "org_1");
    }

    @Test
    void missingUserIdentityOrDisallowedRoleIsForbidden() {
        assertThatThrownBy(() -> tool.execute(context("tenant_001", null), Map.of()))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.FORBIDDEN));
        when(users.findById("tenant_001", "usr_analyst")).thenReturn(Optional.of(
                principal("ANALYST", "tenant_001", "org_1", null, null)));
        assertThatThrownBy(() -> tool.execute(context("tenant_001", "usr_analyst"), Map.of()))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.FORBIDDEN));
        when(users.findById("tenant_001", "usr_off")).thenReturn(Optional.of(
                new PilotUserPrincipal("usr_off", "off", "hash", "停用", "tenant_001", null,
                        "SUPPLIER", false, null, "org_1")));
        assertThatThrownBy(() -> tool.execute(context("tenant_001", "usr_off"), Map.of()))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.FORBIDDEN));
        verifyNoInteractions(materials);
    }

    @Test
    void accountWithoutEnterpriseIsForbidden() {
        when(users.findById("tenant_001", "usr_admin")).thenReturn(Optional.of(
                principal("ADMIN", "tenant_001", null, null, null)));
        assertThatThrownBy(() -> tool.execute(context("tenant_001", "usr_admin"), Map.of()))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.FORBIDDEN));
        verifyNoInteractions(materials);
    }

    private static BidToolContext context(String tenantId, String userId) {
        return new BidToolContext(tenantId, null, "project_001", "task_ask", "viewer", null, userId);
    }

    private static PilotUserPrincipal principal(String role, String tenantId, String orgId,
            String orgName, String supplierSubject) {
        return new PilotUserPrincipal("usr_test", "tester", "hash", "测试用户", tenantId,
                "project_001", role, true, null, orgId, orgName, supplierSubject);
    }
}
