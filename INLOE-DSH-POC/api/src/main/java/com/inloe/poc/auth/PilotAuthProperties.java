package com.inloe.poc.auth;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 试点登录配置。账号由环境变量注入，仓库不保存任何默认口令。
 */
@ConfigurationProperties(prefix = "inloe.auth")
public record PilotAuthProperties(
        int maxFailedAttempts,
        int lockMinutes,
        int absoluteSessionHours,
        Bootstrap bootstrap) {

    public PilotAuthProperties {
        if (maxFailedAttempts <= 0) {
            maxFailedAttempts = 5;
        }
        if (lockMinutes <= 0) {
            lockMinutes = 15;
        }
        if (absoluteSessionHours <= 0) {
            absoluteSessionHours = 8;
        }
        if (bootstrap == null) {
            bootstrap = new Bootstrap(null, null, null, null, null, null, null, null, null, null, null);
        }
    }

    public record Bootstrap(
            String tenantId,
            String projectId,
            String adminUsername,
            String adminPassword,
            String adminDisplayName,
            String submitterUsername,
            String submitterPassword,
            String submitterDisplayName,
            String approverUsername,
            String approverPassword,
            String approverDisplayName) {

        public Bootstrap {
            if (tenantId == null || tenantId.isBlank()) {
                tenantId = "tenant_001";
            }
            if (projectId == null || projectId.isBlank()) {
                projectId = "project_001";
            }
            if (adminUsername == null || adminUsername.isBlank()) {
                adminUsername = "admin";
            }
            if (adminDisplayName == null || adminDisplayName.isBlank()) {
                adminDisplayName = "试点管理员";
            }
            if (submitterUsername == null || submitterUsername.isBlank()) {
                submitterUsername = "submitter1";
            }
            if (submitterDisplayName == null || submitterDisplayName.isBlank()) {
                submitterDisplayName = "试点提交人";
            }
            if (approverUsername == null || approverUsername.isBlank()) {
                approverUsername = "approver1";
            }
            if (approverDisplayName == null || approverDisplayName.isBlank()) {
                approverDisplayName = "试点审批人";
            }
        }
    }
}
