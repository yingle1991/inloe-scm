package com.inloe.poc.web;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.data.DataCredentialException;
import com.inloe.poc.data.DataCredentialStore;
import com.inloe.poc.persistence.TaskPersistence;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 企业数据范围（数仓只读凭证）配置：ADMIN 维护，令牌只进不出（返回仅展示尾号）。
 * 原 SSR「模型设置」页底部区块已合并至管理端「模型配置」页。
 */
@RestController
@RequestMapping("/api/data-credential")
public class DataCredentialController {

    private final DataCredentialStore store;
    private final TaskPersistence persistence;

    public DataCredentialController(DataCredentialStore store, TaskPersistence persistence) {
        this.store = store;
        this.persistence = persistence;
    }

    public record SaveRequest(
            String companyName,
            String companyCode,
            String token,
            String baseUrl,
            Boolean clearToken,
            Boolean enabled) {
    }

    @GetMapping
    public Map<String, Object> get(@AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("credential", store.view(user.tenantId()).orElse(null));
        body.put("defaultCompanyName", store.defaultCompanyName());
        body.put("secretConfigured", store.secretConfigured());
        return body;
    }

    @PutMapping
    public Map<String, Object> save(
            @RequestBody SaveRequest request, @AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        boolean enabled = request.enabled() == null || request.enabled();
        Map<String, Object> view = store.save(user.tenantId(), user.userId(),
                new DataCredentialStore.SaveRequest(
                        request.companyName(),
                        request.companyCode(),
                        request.token(),
                        request.baseUrl(),
                        Boolean.TRUE.equals(request.clearToken()),
                        enabled));
        persistence.recordAudit(user.tenantId(), user.userId(), "HUMAN", "DATA_CREDENTIAL_SAVED",
                user.tenantId(), Map.of(
                        "companyName", String.valueOf(view.get("companyName")),
                        "hasToken", Boolean.TRUE.equals(view.get("hasToken")),
                        "enabled", Boolean.TRUE.equals(view.get("enabled"))));
        return view;
    }

    private void requireAdmin(PilotUserPrincipal user) {
        if (!"ADMIN".equals(user.role())) {
            throw new AccessDeniedException("只有管理员可以维护企业数据范围");
        }
    }

    @ExceptionHandler(DataCredentialException.class)
    public ResponseEntity<Map<String, Object>> credentialError(DataCredentialException e) {
        return ResponseEntity.status(e.status())
                .body(Map.of("error", Map.of("code", e.code(), "message", e.getMessage())));
    }
}
