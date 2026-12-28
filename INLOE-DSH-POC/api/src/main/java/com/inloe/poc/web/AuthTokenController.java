package com.inloe.poc.web;

import com.inloe.poc.auth.AuthTokenService;
import com.inloe.poc.auth.TokenLoginException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 插件/服务端使用的令牌认证入口（登录、校验、吊销）：不创建浏览器会话，不依赖 CSRF。 */
@RestController
@RequestMapping("/api/auth/token")
public class AuthTokenController {

    private final AuthTokenService tokens;

    public AuthTokenController(AuthTokenService tokens) {
        this.tokens = tokens;
    }

    public record TokenLoginRequest(
            @NotBlank @Size(max = 64) String username,
            @NotBlank @Size(max = 128) String password,
            @Size(max = 32) String app) {
    }

    public record TokenRequest(@NotBlank @Size(max = 128) String token) {
    }

    @PostMapping("/login")
    public Map<String, Object> login(@Valid @RequestBody TokenLoginRequest request) {
        AuthTokenService.LoginResult result = tokens.login(request.username(), request.password(), request.app());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("identity", result.identity());
        body.put("permissions", result.permissions());
        body.put("session", Map.of("token", result.token(), "expires_in", result.expiresIn()));
        return body;
    }

    @PostMapping("/verify")
    public Map<String, Object> verify(@Valid @RequestBody TokenRequest request) {
        return tokens.verify(request.token()).responseBody();
    }

    @PostMapping("/logout")
    public Map<String, Object> logout(@Valid @RequestBody TokenRequest request) {
        tokens.logout(request.token());
        return Map.of("ok", true);
    }

    @ExceptionHandler(TokenLoginException.class)
    public ResponseEntity<Map<String, Object>> rejected(TokenLoginException e) {
        return ResponseEntity.status(e.status())
                .body(Map.of("error", Map.of("code", e.code(), "message", e.getMessage())));
    }
}
