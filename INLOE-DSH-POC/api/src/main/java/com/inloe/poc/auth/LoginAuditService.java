package com.inloe.poc.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 登录成功/失败旁路：只影响计数、锁定与审计，不阻断认证结果。
 * 浏览器登录与 API 令牌登录共用同一套失败计数与锁定状态。
 */
@Service
public class LoginAuditService {

    private static final Logger log = LoggerFactory.getLogger(LoginAuditService.class);

    private final AuthRepository repository;
    private final PilotAuthProperties props;

    public LoginAuditService(AuthRepository repository, PilotAuthProperties props) {
        this.repository = repository;
        this.props = props;
    }

    public void recordSuccess(String username, LoginSource source) {
        try {
            repository.recordSuccess(username);
            repository.auditLogin(username, "LOGIN_SUCCEEDED",
                    detail(source, "SUCCESS", null, null));
        } catch (RuntimeException e) {
            log.warn("login success bookkeeping failed for {}: {}", username, e.getMessage());
        }
    }

    /** 记录一次凭据错误；达到阈值时锁定账号并额外写 LOGIN_LOCKED。 */
    public boolean recordFailure(String username, LoginSource source) {
        try {
            boolean locked = repository.recordFailure(
                    username, props.maxFailedAttempts(), props.lockMinutes());
            repository.auditLogin(username, "LOGIN_FAILED",
                    detail(source, "FAILED", "BAD_CREDENTIALS", null));
            if (locked) {
                repository.auditLogin(username, "LOGIN_LOCKED",
                        detail(source, "FAILED", "LOCKED", props.lockMinutes()));
            }
            return locked;
        } catch (RuntimeException e) {
            log.warn("login failure bookkeeping failed for {}: {}", username, e.getMessage());
            return false;
        }
    }

    public void recordRejected(String username, String reason, LoginSource source) {
        try {
            repository.auditLogin(username, "LOGIN_REJECTED",
                    detail(source, "FAILED", reason, null));
        } catch (RuntimeException e) {
            log.warn("login rejection bookkeeping failed for {}: {}", username, e.getMessage());
        }
    }

    public void recordLogout(String username, LoginSource source) {
        try {
            repository.auditLogin(username, "LOGOUT", detail(source, "SUCCESS", null, null));
        } catch (RuntimeException e) {
            log.warn("logout bookkeeping failed for {}: {}", username, e.getMessage());
        }
    }

    private static String detail(LoginSource source, String result, String reason, Integer lockMinutes) {
        StringBuilder json = new StringBuilder("{\"source\":\"")
                .append(escape(source.value()))
                .append("\",\"result\":\"")
                .append(escape(result))
                .append('"');
        if (reason != null) {
            json.append(",\"reason\":\"").append(escape(reason)).append('"');
        }
        if (lockMinutes != null) {
            json.append(",\"lockMinutes\":").append(lockMinutes);
        }
        return json.append('}').toString();
    }

    private static String escape(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
