package com.inloe.poc.web;

import com.inloe.poc.auth.AuthTokenService;
import com.inloe.poc.auth.TokenLoginException;
import com.inloe.poc.bid.tools.BidToolException;
import com.inloe.poc.config.InternalApiProperties;
import jakarta.validation.Valid;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 内部令牌校验（introspection）：供网关等服务端把用户令牌换成当前身份与权限，仅内网可达。
 * 调用方须在 X-Internal-Token 头携带 inloe.internal.token-secret，未通过时不触碰用户令牌。
 */
@RestController
@RequestMapping("/internal/auth")
public class InternalAuthController {

    static final String CALLER_HEADER = "X-Internal-Token";

    private final AuthTokenService tokens;
    private final InternalApiProperties props;

    public InternalAuthController(AuthTokenService tokens, InternalApiProperties props) {
        this.tokens = tokens;
        this.props = props;
    }

    @PostMapping("/verify")
    public Map<String, Object> verify(
            @RequestHeader(value = CALLER_HEADER, required = false) String callerToken,
            @Valid @RequestBody AuthTokenController.TokenRequest request) {
        requireTrustedCaller(callerToken);
        return tokens.verify(request.token()).responseBody();
    }

    private void requireTrustedCaller(String callerToken) {
        String secret = props.tokenSecret();
        if (secret == null || secret.isBlank()) {
            throw new TokenLoginException(503, "AUTH_UNAVAILABLE", "内部调用密钥未配置");
        }
        if (callerToken == null || callerToken.isBlank()) {
            throw new TokenLoginException(401, BidToolException.TOKEN_MISSING, "缺少内部调用凭证");
        }
        if (!MessageDigest.isEqual(
                secret.getBytes(StandardCharsets.UTF_8), callerToken.trim().getBytes(StandardCharsets.UTF_8))) {
            throw new TokenLoginException(401, BidToolException.TOKEN_INVALID, "内部调用凭证不正确");
        }
    }

    @ExceptionHandler(TokenLoginException.class)
    public ResponseEntity<Map<String, Object>> rejected(TokenLoginException e) {
        return ResponseEntity.status(e.status())
                .body(Map.of("error", Map.of("code", e.code(), "message", e.getMessage())));
    }
}
