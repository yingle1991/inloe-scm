package com.inloe.poc.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;

/**
 * API 令牌认证：复用 Spring Security 的密码校验与账号锁定状态，
 * 成功后签发不透明令牌并落库 SHA-256 摘要；校验与吊销均按摘要查会话。
 */
@Service
public class AuthTokenService {

    private static final Logger log = LoggerFactory.getLogger(AuthTokenService.class);
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final HexFormat HEX = HexFormat.of();

    private final AuthenticationManager authenticationManager;
    private final AuthPermissions permissions;
    private final AuthRepository users;
    private final AuthSessionRepository sessions;
    private final LoginAuditService audit;
    private final PilotAuthProperties props;

    public AuthTokenService(
            AuthenticationManager authenticationManager,
            AuthPermissions permissions,
            AuthRepository users,
            AuthSessionRepository sessions,
            LoginAuditService audit,
            PilotAuthProperties props) {
        this.authenticationManager = authenticationManager;
        this.permissions = permissions;
        this.users = users;
        this.sessions = sessions;
        this.audit = audit;
        this.props = props;
    }

    public record LoginResult(
            Map<String, Object> identity,
            List<String> permissions,
            String token,
            long expiresIn) {
    }

    public record VerifyResult(
            Map<String, Object> identity,
            List<String> permissions,
            long expiresIn,
            Instant expiresAt) {

        public Map<String, Object> responseBody() {
            Map<String, Object> session = new LinkedHashMap<>();
            session.put("expires_in", expiresIn);
            session.put("expires_at", expiresAt.toString());
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("ok", true);
            body.put("identity", identity);
            body.put("permissions", permissions);
            body.put("session", session);
            return body;
        }
    }

    /** 令牌校验结果：Bearer 过滤器用 principal 注入 SecurityContext，verify 接口用它生成响应。 */
    public record TokenAuth(
            PilotUserPrincipal principal,
            List<String> permissions,
            long expiresIn,
            Instant expiresAt) {
    }

    public LoginResult login(String rawUsername, String password, String rawApp) {
        String username = rawUsername == null ? "" : rawUsername.trim();
        String app = AuthPermissions.normalizeApp(rawApp);
        Authentication authentication = authenticate(username, password);
        if (!(authentication.getPrincipal() instanceof PilotUserPrincipal user)) {
            audit.recordRejected(username, "PRINCIPAL_INVALID", LoginSource.API_TOKEN);
            throw new TokenLoginException(401, "BAD_CREDENTIALS", "账号或密码错误");
        }
        List<String> granted = permissions.resolve(app, user.role());
        if (granted.isEmpty()) {
            audit.recordRejected(user.username(), "NO_APP_PERMISSION", LoginSource.API_TOKEN);
            throw new TokenLoginException(403, "NO_APP_PERMISSION", "该账号未获得 Inloe 权限");
        }
        IssuedToken issued;
        try {
            issued = issue(user, app);
        } catch (RuntimeException e) {
            log.warn("token session persist failed for {}: {}", user.username(), e.getMessage());
            audit.recordRejected(user.username(), "TOKEN_ISSUE_FAILED", LoginSource.API_TOKEN);
            throw new TokenLoginException(503, "AUTH_UNAVAILABLE", "登录服务暂不可用，请稍后再试");
        }
        audit.recordSuccess(user.username(), LoginSource.API_TOKEN);
        return new LoginResult(identity(user), List.copyOf(granted), issued.token(), issued.expiresIn());
    }

    /**
     * 校验令牌：身份与权限取自 sys_user 当前状态，不信任会话里的角色快照。
     * 登录失败锁定只限制密码校验，不影响已签发的令牌。
     */
    public VerifyResult verify(String token) {
        TokenAuth auth = authenticate(token);
        return new VerifyResult(
                identity(auth.principal()), auth.permissions(), auth.expiresIn(), auth.expiresAt());
    }

    /**
     * 校验令牌并返回登录主体：身份与权限取自 sys_user 当前状态，不信任会话里的角色快照。
     * 登录失败锁定只限制密码校验，不影响已签发的令牌。
     */
    public TokenAuth authenticate(String token) {
        Instant now = Instant.now();
        AuthSessionRepository.SessionRow session = activeSession(hashToken(token), now);
        if (session == null) {
            throw invalidToken();
        }
        PilotUserPrincipal user;
        try {
            user = users.findById(session.tenantId(), session.userId()).orElse(null);
        } catch (RuntimeException e) {
            throw unavailable("token user lookup", e);
        }
        if (user == null) {
            throw invalidToken();
        }
        if (!user.isEnabled()) {
            audit.recordRejected(user.username(), "ACCOUNT_DISABLED", LoginSource.API_TOKEN);
            throw new TokenLoginException(401, "ACCOUNT_DISABLED", "账号已停用");
        }
        List<String> granted = permissions.resolve(session.app(), user.role());
        if (granted.isEmpty()) {
            audit.recordRejected(user.username(), "NO_APP_PERMISSION", LoginSource.API_TOKEN);
            throw new TokenLoginException(403, "NO_APP_PERMISSION", "该账号未获得 Inloe 权限");
        }
        try {
            sessions.touch(session.sessionId(), now);
        } catch (RuntimeException e) {
            throw unavailable("token session touch", e);
        }
        long expiresIn = Math.max(0, Duration.between(now, session.expiresAt()).getSeconds());
        return new TokenAuth(user, List.copyOf(granted), expiresIn, session.expiresAt());
    }

    /** 吊销令牌；未知或已失效的令牌同样返回成功，避免暴露令牌是否存在。 */
    public void logout(String token) {
        Instant now = Instant.now();
        String tokenHash = hashToken(token);
        AuthSessionRepository.SessionRow session = activeSession(tokenHash, now);
        if (session == null) {
            return;
        }
        boolean revoked;
        try {
            revoked = sessions.revoke(tokenHash, now);
        } catch (RuntimeException e) {
            throw unavailable("token revoke", e);
        }
        if (revoked) {
            audit.recordLogout(session.username(), LoginSource.API_TOKEN);
        }
    }

    private AuthSessionRepository.SessionRow activeSession(String tokenHash, Instant now) {
        try {
            return sessions.findActive(tokenHash, now).orElse(null);
        } catch (RuntimeException e) {
            throw unavailable("token session lookup", e);
        }
    }

    private static TokenLoginException invalidToken() {
        return new TokenLoginException(401, "TOKEN_INVALID", "登录已失效，请重新登录");
    }

    private TokenLoginException unavailable(String step, RuntimeException cause) {
        log.warn("{} failed: {}", step, cause.getMessage());
        return new TokenLoginException(503, "AUTH_UNAVAILABLE", "认证服务暂不可用，请稍后再试");
    }

    private Authentication authenticate(String username, String password) {
        UsernamePasswordAuthenticationToken request =
                new UsernamePasswordAuthenticationToken(username, password);
        request.setDetails(LoginSource.API_TOKEN);
        try {
            return authenticationManager.authenticate(request);
        } catch (LockedException e) {
            audit.recordRejected(username, "ACCOUNT_LOCKED", LoginSource.API_TOKEN);
            throw new TokenLoginException(401, "ACCOUNT_LOCKED", "账号已临时锁定，请稍后再试");
        } catch (DisabledException e) {
            audit.recordRejected(username, "ACCOUNT_DISABLED", LoginSource.API_TOKEN);
            throw new TokenLoginException(401, "ACCOUNT_DISABLED", "账号已停用");
        } catch (BadCredentialsException | UsernameNotFoundException e) {
            audit.recordFailure(username, LoginSource.API_TOKEN);
            throw new TokenLoginException(401, "BAD_CREDENTIALS", "账号或密码错误");
        } catch (AuthenticationException e) {
            audit.recordRejected(username, e.getClass().getSimpleName(), LoginSource.API_TOKEN);
            throw new TokenLoginException(401, "BAD_CREDENTIALS", "账号或密码错误");
        }
    }

    private IssuedToken issue(PilotUserPrincipal user, String app) {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        long expiresIn = Duration.ofHours(props.absoluteSessionHours()).toSeconds();
        Instant expiresAt = Instant.now().plusSeconds(expiresIn);
        sessions.insert(
                newSessionId(),
                hashToken(token),
                user.userId(),
                user.tenantId(),
                user.username(),
                user.role(),
                app,
                expiresAt);
        return new IssuedToken(token, expiresIn);
    }

    private static Map<String, Object> identity(PilotUserPrincipal user) {
        Map<String, Object> identity = new LinkedHashMap<>();
        identity.put("username", user.username());
        identity.put("user_id", user.userId());
        identity.put("name", user.displayName());
        identity.put("dept", dept(user));
        identity.put("role", user.role());
        identity.put("tenant_id", user.tenantId());
        identity.put("project_id", user.projectId());
        return identity;
    }

    private static String dept(PilotUserPrincipal user) {
        if (user.orgName() != null && !user.orgName().isBlank()) {
            return user.orgName();
        }
        return user.orgId() == null ? "" : user.orgId();
    }

    private static String newSessionId() {
        String hex = UUID.randomUUID().toString().replace("-", "");
        return "ses_" + hex.substring(0, 22);
    }

    static String hashToken(String token) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HEX.formatHex(digest.digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private record IssuedToken(String token, long expiresIn) {
    }
}
