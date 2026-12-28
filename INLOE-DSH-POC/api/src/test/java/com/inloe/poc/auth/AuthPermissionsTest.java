package com.inloe.poc.auth;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class AuthPermissionsTest {

    private final AuthPermissions permissions = new AuthPermissions();

    @Test
    void adminMapsToAdminPermission() {
        assertThat(permissions.resolve("inloe", "ADMIN")).containsExactly("admin");
    }

    @Test
    void otherJavaRolesMapToViewer() {
        for (String role : new String[] {"SUBMITTER", "APPROVER", "ANALYST", "SUPPLIER"}) {
            assertThat(permissions.resolve("inloe", role)).containsExactly("viewer");
        }
    }

    @Test
    void unknownRoleOrAppGetsNoPermission() {
        assertThat(permissions.resolve("inloe", "GUEST")).isEmpty();
        assertThat(permissions.resolve("inloe", null)).isEmpty();
        assertThat(permissions.resolve("other-app", "ADMIN")).isEmpty();
    }

    @Test
    void roleAndAppAreNormalized() {
        assertThat(permissions.resolve(" INLOE ", " admin ")).containsExactly("admin");
        assertThat(AuthPermissions.normalizeApp(null)).isEqualTo("inloe");
        assertThat(AuthPermissions.normalizeApp("  ")).isEqualTo("inloe");
        assertThat(AuthPermissions.normalizeApp(" InLoe ")).isEqualTo("inloe");
    }
}
