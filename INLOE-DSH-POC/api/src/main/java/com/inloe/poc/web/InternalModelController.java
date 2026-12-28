package com.inloe.poc.web;

import com.inloe.poc.auth.PilotAuthProperties;
import com.inloe.poc.auth.TokenLoginException;
import com.inloe.poc.bid.tools.BidToolException;
import com.inloe.poc.config.InternalApiProperties;
import com.inloe.poc.model.ModelProviderStore;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 内部受管配置查询：zc-mcp-gateway 用内部令牌拉取由 INLOE 管理端「模型配置」派生的
 * 插件受管模型段，保证平台与 Inloe 插件共用同一份模型配置。仅内网可达。
 */
@RestController
@RequestMapping("/internal/model-providers")
public class InternalModelController {

    static final String CALLER_HEADER = "X-Internal-Token";

    private final ModelProviderStore store;
    private final InternalApiProperties props;
    private final PilotAuthProperties authProps;

    public InternalModelController(
            ModelProviderStore store, InternalApiProperties props, PilotAuthProperties authProps) {
        this.store = store;
        this.props = props;
        this.authProps = authProps;
    }

    @GetMapping("/managed")
    public Map<String, Object> managed(
            @RequestHeader(value = CALLER_HEADER, required = false) String callerToken,
            @RequestParam(value = "app", required = false, defaultValue = "inloe") String app,
            @RequestParam(value = "tenant", required = false) String tenant) {
        requireTrustedCaller(callerToken);
        String targetApp = app == null ? "" : app.trim();
        Map<String, Object> sections = new LinkedHashMap<>();
        if ("inloe".equals(targetApp)) {
            String tenantId = tenant == null || tenant.isBlank()
                    ? authProps.bootstrap().tenantId()
                    : tenant.trim();
            sections.put("model", store.managedSection(tenantId));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("app", targetApp);
        body.put("sections", sections);
        return body;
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
