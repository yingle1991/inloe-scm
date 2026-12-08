package com.inloe.poc.auth;

import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * 用环境变量初始化试点账号。未提供口令的账号直接跳过，仓库内没有默认密码。
 */
@Component
public class PilotUserBootstrap implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(PilotUserBootstrap.class);

    private final PilotAuthProperties props;
    private final AuthRepository repository;
    private final PasswordEncoder encoder;
    private final com.inloe.poc.org.OrgRepository orgs;

    public PilotUserBootstrap(PilotAuthProperties props, AuthRepository repository, PasswordEncoder encoder,
            com.inloe.poc.org.OrgRepository orgs) {
        this.props = props;
        this.repository = repository;
        this.encoder = encoder;
        this.orgs = orgs;
    }

    @Override
    public void run(ApplicationArguments args) {
        PilotAuthProperties.Bootstrap bootstrap = props.bootstrap();
        String rootOrgId;
        try {
            rootOrgId = orgs.ensureRoot(props.bootstrap().tenantId());
        } catch (RuntimeException e) {
            log.warn("root org bootstrap failed for tenant {}: {}",
                    props.bootstrap().tenantId(), e.getMessage());
            rootOrgId = null;
        }
        Set<String> usernames = new HashSet<>();
        create("ADMIN", bootstrap.adminUsername(), bootstrap.adminPassword(), bootstrap.adminDisplayName(),
                bootstrap.projectId(), usernames, rootOrgId);
        create("SUBMITTER", bootstrap.submitterUsername(), bootstrap.submitterPassword(),
                bootstrap.submitterDisplayName(), bootstrap.projectId(), usernames, rootOrgId);
        create("APPROVER", bootstrap.approverUsername(), bootstrap.approverPassword(),
                bootstrap.approverDisplayName(), bootstrap.projectId(), usernames, rootOrgId);
    }

    private void create(
            String role,
            String username,
            String password,
            String displayName,
            String projectId,
            Set<String> usernames,
            String orgId) {
        if (password == null || password.isBlank()) {
            log.warn("pilot account {} not bootstrapped: password env is not set", username);
            return;
        }
        String name = username.trim();
        validate(role, name, password, displayName);
        if (!usernames.add(name)) {
            throw new IllegalStateException("pilot account usernames must be distinct: " + name);
        }
        repository.upsertAccount(
                newUserId(),
                name,
                encoder.encode(password),
                displayName.trim(),
                props.bootstrap().tenantId(),
                projectId,
                role,
                orgId);
        log.info("pilot account ready: {} ({}) org={}", name, role, orgId);
    }

    private static void validate(String role, String username, String password, String displayName) {
        if (username.length() > 64) {
            throw new IllegalStateException("pilot username too long: " + role);
        }
        if (displayName == null || displayName.isBlank() || displayName.length() > 128) {
            throw new IllegalStateException("pilot display name invalid: " + role);
        }
        int bytes = password.getBytes(StandardCharsets.UTF_8).length;
        if (password.length() < 10 || bytes > 72) {
            throw new IllegalStateException(
                    "pilot password for " + role + " must be at least 10 chars and at most 72 UTF-8 bytes");
        }
    }

    private static String newUserId() {
        String hex = UUID.randomUUID().toString().replace("-", "");
        return "usr_" + hex.substring(0, 22);
    }
}
