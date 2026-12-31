package com.inloe.poc.web;

import com.inloe.poc.auth.TokenLoginException;
import com.inloe.poc.bid.tools.BidToolException;
import com.inloe.poc.config.InternalApiProperties;
import com.inloe.poc.token.TokenUsageDtos;
import com.inloe.poc.token.TokenUsageException;
import com.inloe.poc.token.TokenUsageService;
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

/** 网关内部用量入账：使用内部令牌鉴权，仅内网可达。 */
@RestController
@RequestMapping("/internal/token-usage")
public class InternalTokenUsageController {

    static final String CALLER_HEADER = "X-Internal-Token";

    private final TokenUsageService service;
    private final InternalApiProperties props;

    public InternalTokenUsageController(TokenUsageService service, InternalApiProperties props) {
        this.service = service;
        this.props = props;
    }

    @PostMapping("/ingest")
    public TokenUsageDtos.IngestResult ingest(
            @RequestHeader(value = CALLER_HEADER, required = false) String callerToken,
            @RequestBody(required = false) TokenUsageDtos.UsageBatchRequest request) {
        requireTrustedCaller(callerToken);
        return service.ingestInternal(request);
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

    @ExceptionHandler(TokenUsageException.class)
    public ResponseEntity<Map<String, Object>> usageError(TokenUsageException e) {
        return ResponseEntity.status(e.status())
                .body(Map.of("error", Map.of("code", e.code(), "message", e.getMessage())));
    }
}
