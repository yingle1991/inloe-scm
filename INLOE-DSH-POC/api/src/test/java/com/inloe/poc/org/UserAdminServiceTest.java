package com.inloe.poc.org;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.inloe.poc.auth.AuthRepository;
import com.inloe.poc.bid.BidProject;
import com.inloe.poc.bid.BidProjectRepository;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;

class UserAdminServiceTest {

    private AuthRepository users;
    private OrgRepository orgs;
    private PasswordEncoder encoder;
    private BidProjectRepository projects;
    private UserAdminService service;

    @BeforeEach
    void setUp() {
        users = mock(AuthRepository.class);
        orgs = mock(OrgRepository.class);
        encoder = mock(PasswordEncoder.class);
        projects = mock(BidProjectRepository.class);
        service = new UserAdminService(users, orgs, encoder, projects);
        when(orgs.find("tenant_001", "org_a")).thenReturn(Optional.of(org("org_a")));
        when(encoder.encode("longpassword1")).thenReturn("ENC");
        when(projects.find("tenant_001", "prj_1")).thenReturn(Optional.of(new BidProject(
                "prj_1", "tenant_001", "投标项目", "C-1", "招标人", "BIDDER", null, "tender", null,
                LocalDateTime.of(2026, 12, 1, 9, 0), "org_a")));
    }

    @Test
    void createValidatesUsernameAndPassword() {
        assertThatThrownBy(() -> service.create("tenant_001",
                new UserAdminService.CreateRequest("ab", "longpassword1", "张三", "ANALYST", "org_a")))
                .isInstanceOf(OrgException.class)
                .hasMessageContaining("用户名");

        when(users.usernameExists("tester")).thenReturn(true);
        assertThatThrownBy(() -> service.create("tenant_001",
                new UserAdminService.CreateRequest("tester", "longpassword1", "张三", "ANALYST", "org_a")))
                .isInstanceOf(OrgException.class)
                .hasMessageContaining("已存在");

        when(users.usernameExists("tester2")).thenReturn(false);
        assertThatThrownBy(() -> service.create("tenant_001",
                new UserAdminService.CreateRequest("tester2", "short", "张三", "ANALYST", "org_a")))
                .isInstanceOf(OrgException.class)
                .hasMessageContaining("口令");

        verify(users, never()).insertUser(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void createStoresEncodedPasswordRoleAndOrg() {
        when(users.usernameExists("tester")).thenReturn(false);

        String userId = service.create("tenant_001",
                new UserAdminService.CreateRequest("tester", "longpassword1", "张三", "analyst", "org_a"));

        assertThat(userId).startsWith("usr_");
        verify(users).insertUser(userId, "tester", "ENC", "张三", "tenant_001", "org_a", "ANALYST");
    }

    @Test
    void createRejectsUnknownOrg() {
        when(users.usernameExists("tester")).thenReturn(false);

        assertThatThrownBy(() -> service.create("tenant_001",
                new UserAdminService.CreateRequest("tester", "longpassword1", "张三", "ANALYST", "org_x")))
                .isInstanceOf(OrgException.class)
                .hasMessageContaining("组织不存在");
    }

    @Test
    void createSupplierRequiresBoundBidProject() {
        when(users.usernameExists("tester")).thenReturn(false);

        assertThatThrownBy(() -> service.create("tenant_001",
                new UserAdminService.CreateRequest("tester", "longpassword1", "供应商", "SUPPLIER", "org_a",
                        null)))
                .isInstanceOf(OrgException.class)
                .hasMessageContaining("必须绑定投标项目");
        verify(users, never()).insertUser(any(), any(), any(), any(), any(), any(), any());

        String userId = service.create("tenant_001",
                new UserAdminService.CreateRequest("tester", "longpassword1", "供应商", "SUPPLIER", "org_a",
                        "prj_1"));
        verify(users).setProjectId("tenant_001", userId, "prj_1");
    }

    @Test
    void updateSupplierBindsProject() {
        when(users.listUsers("tenant_001"))
                .thenReturn(List.of(row("usr_1", "org_a", "SUPPLIER", "ACTIVE")));

        service.update("tenant_001", "usr_admin", "usr_1",
                new UserAdminService.UpdateRequest("供应商", "SUPPLIER", "org_a", "ACTIVE", null, List.of(),
                        "prj_1"));

        verify(users).setProjectId("tenant_001", "usr_1", "prj_1");
    }

    @Test
    void updateBlocksSelfDemoteOrDisable() {
        when(users.listUsers("tenant_001")).thenReturn(List.of(row("usr_admin", "org_a", "ADMIN", "ACTIVE")));

        assertThatThrownBy(() -> service.update("tenant_001", "usr_admin", "usr_admin",
                new UserAdminService.UpdateRequest("管理员", "APPROVER", "org_a", "ACTIVE", null, List.of())))
                .isInstanceOf(OrgException.class)
                .hasMessageContaining("管理员角色");

        assertThatThrownBy(() -> service.update("tenant_001", "usr_admin", "usr_admin",
                new UserAdminService.UpdateRequest("管理员", "ADMIN", "org_a", "DISABLED", null, List.of())))
                .isInstanceOf(OrgException.class)
                .hasMessageContaining("不能停用自己");
    }

    @Test
    void updateReplacesGrantsAndResetsPassword() {
        when(users.listUsers("tenant_001")).thenReturn(List.of(row("usr_1", "org_a", "ANALYST", "ACTIVE")));

        service.update("tenant_001", "usr_admin", "usr_1",
                new UserAdminService.UpdateRequest("分析员", "ANALYST", "org_a", "ACTIVE",
                        "longpassword1", List.of("org_a")));

        verify(users).updateUser("tenant_001", "usr_1", "分析员", "org_a", "ANALYST", "ACTIVE");
        verify(users).resetPassword("tenant_001", "usr_1", "ENC");
        verify(orgs).replaceGrants("usr_1", List.of("org_a"), "usr_admin");
    }

    @Test
    void setStatusKeepsProfileAndGrantsUntouched() {
        when(users.listUsers("tenant_001")).thenReturn(List.of(row("usr_1", "org_a", "SUBMITTER", "ACTIVE")));

        service.setStatus("tenant_001", "usr_admin", "usr_1", "disabled");

        verify(users).updateUser("tenant_001", "usr_1", "测试用户", "org_a", "SUBMITTER", "DISABLED");
        verify(orgs, never()).replaceGrants(any(), anyList(), any());
    }

    @Test
    void setStatusRejectsDisablingSelf() {
        when(users.listUsers("tenant_001")).thenReturn(List.of(row("usr_admin", "org_a", "ADMIN", "ACTIVE")));

        assertThatThrownBy(() -> service.setStatus("tenant_001", "usr_admin", "usr_admin", "DISABLED"))
                .isInstanceOf(OrgException.class);
    }

    private static AuthRepository.UserRow row(String userId, String orgId, String role, String status) {
        return new AuthRepository.UserRow(userId, userId, "测试用户", "project_001", orgId, role,
                status, null, null);
    }

    private static Org org(String orgId) {
        return new Org(orgId, "tenant_001", null, "CODE", "组织", "/" + orgId + "/", 1, 0,
                "ACTIVE", LocalDateTime.of(2026, 12, 1, 9, 0));
    }
}
