package com.inloe.poc.auth;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

/**
 * 登录主体：租户与项目在登录时确定，后续请求不再信任客户端传入的身份字段。
 */
public record PilotUserPrincipal(
        String userId,
        String username,
        String passwordHash,
        String displayName,
        String tenantId,
        String projectId,
        String role,
        boolean enabled,
        Instant lockedUntil,
        String orgId,
        String orgName,
        String supplierSubject) implements UserDetails {

    /** 兼容旧装配点：未携带组织名称与供应商主体时由后续范围服务兜底。 */
    public PilotUserPrincipal(String userId, String username, String passwordHash, String displayName,
            String tenantId, String projectId, String role, boolean enabled, Instant lockedUntil,
            String orgId, String supplierSubject) {
        this(userId, username, passwordHash, displayName, tenantId, projectId, role, enabled, lockedUntil,
                orgId, null, supplierSubject);
    }

    /** 兼容旧装配点：未携带组织与供应商主体时由后续范围服务兜底。 */
    public PilotUserPrincipal(String userId, String username, String passwordHash, String displayName,
            String tenantId, String projectId, String role, boolean enabled, Instant lockedUntil) {
        this(userId, username, passwordHash, displayName, tenantId, projectId, role, enabled, lockedUntil,
                null, null, null);
    }

    /** 兼容旧装配点：未携带供应商主体。 */
    public PilotUserPrincipal(String userId, String username, String passwordHash, String displayName,
            String tenantId, String projectId, String role, boolean enabled, Instant lockedUntil, String orgId) {
        this(userId, username, passwordHash, displayName, tenantId, projectId, role, enabled, lockedUntil,
                orgId, null, null);
    }

    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        return List.of(new SimpleGrantedAuthority("ROLE_" + role));
    }

    @Override
    public String getPassword() {
        return passwordHash;
    }

    @Override
    public String getUsername() {
        return username;
    }

    @Override
    public boolean isAccountNonExpired() {
        return true;
    }

    @Override
    public boolean isAccountNonLocked() {
        return lockedUntil == null || lockedUntil.isBefore(Instant.now());
    }

    @Override
    public boolean isCredentialsNonExpired() {
        return true;
    }

    @Override
    public boolean isEnabled() {
        return enabled;
    }
}
