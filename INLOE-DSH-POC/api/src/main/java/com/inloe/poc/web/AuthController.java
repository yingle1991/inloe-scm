package com.inloe.poc.web;

import com.inloe.poc.auth.AbsoluteSessionTimeoutFilter;
import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.data.DataCredentialStore;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthenticationManager authenticationManager;
    private final DataCredentialStore dataCredentials;

    public AuthController(AuthenticationManager authenticationManager, DataCredentialStore dataCredentials) {
        this.authenticationManager = authenticationManager;
        this.dataCredentials = dataCredentials;
    }

    public record LoginRequest(
            @NotBlank @Size(max = 64) String username,
            @NotBlank @Size(max = 128) String password) {
    }

    @GetMapping("/me")
    public Map<String, Object> me(@AuthenticationPrincipal PilotUserPrincipal user) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("userId", user.userId());
        body.put("username", user.username());
        body.put("displayName", user.displayName());
        body.put("tenantId", user.tenantId());
        body.put("projectId", user.projectId());
        body.put("role", user.role());
        body.put("companyName", companyName(user.tenantId()));
        return body;
    }

    /** 问数口径展示：优先租户配置的企业全称，未配置时用默认口径。 */
    private String companyName(String tenantId) {
        try {
            return dataCredentials.companyName(tenantId).orElseGet(dataCredentials::defaultCompanyName);
        } catch (RuntimeException e) {
            return dataCredentials.defaultCompanyName();
        }
    }

    @GetMapping("/csrf")
    public Map<String, Object> csrf(CsrfToken token) {
        return Map.of(
                "token", token.getToken(),
                "headerName", token.getHeaderName(),
                "parameterName", token.getParameterName());
    }

    /** 供管理端 SPA 使用的 JSON 登录：与表单登录共用认证、锁定与审计。 */
    @PostMapping("/login")
    public Map<String, Object> login(
            @Valid @RequestBody LoginRequest request, HttpServletRequest http) {
        Authentication authentication;
        try {
            authentication = authenticationManager.authenticate(
                    new UsernamePasswordAuthenticationToken(request.username().trim(), request.password()));
        } catch (LockedException e) {
            throw new LoginRejected("ACCOUNT_LOCKED", "账号已临时锁定，请稍后再试");
        } catch (DisabledException e) {
            throw new LoginRejected("ACCOUNT_DISABLED", "账号已停用");
        } catch (AuthenticationException e) {
            throw new LoginRejected("BAD_CREDENTIALS", "账号或密码错误");
        }
        if (http.getSession(false) != null) {
            http.changeSessionId();
        }
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
        var session = http.getSession(true);
        session.setAttribute(
                HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, context);
        session.setAttribute(
                AbsoluteSessionTimeoutFilter.AUTHENTICATED_AT, System.currentTimeMillis());
        return me((PilotUserPrincipal) authentication.getPrincipal());
    }

    @ExceptionHandler(LoginRejected.class)
    public ResponseEntity<Map<String, Object>> loginRejected(LoginRejected e) {
        return ResponseEntity.status(401)
                .body(Map.of("error", Map.of("code", e.code, "message", e.getMessage())));
    }

    static final class LoginRejected extends RuntimeException {
        private final String code;

        LoginRejected(String code, String message) {
            super(message);
            this.code = code;
        }

        String code() {
            return code;
        }
    }
}
