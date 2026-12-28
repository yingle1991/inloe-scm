package com.inloe.poc.auth;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Component;

/** Java 角色到应用权限的唯一映射；无映射的角色或应用拒绝签发令牌。 */
@Component
public class AuthPermissions {

    public static final String APP_INLOE = "inloe";

    private static final Map<String, List<String>> ROLE_PERMISSIONS = Map.of(
            "ADMIN", List.of("admin"),
            "SUBMITTER", List.of("viewer"),
            "APPROVER", List.of("viewer"),
            "ANALYST", List.of("viewer"),
            "SUPPLIER", List.of("viewer"));

    public static String normalizeApp(String app) {
        if (app == null || app.isBlank()) {
            return APP_INLOE;
        }
        return app.trim().toLowerCase(Locale.ROOT);
    }

    public List<String> resolve(String app, String role) {
        if (!APP_INLOE.equals(normalizeApp(app)) || role == null) {
            return List.of();
        }
        return ROLE_PERMISSIONS.getOrDefault(role.trim().toUpperCase(Locale.ROOT), List.of());
    }
}
