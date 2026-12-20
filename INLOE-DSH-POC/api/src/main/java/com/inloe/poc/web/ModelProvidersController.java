package com.inloe.poc.web;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.model.ModelProviderDtos;
import com.inloe.poc.model.ModelProviderException;
import com.inloe.poc.model.ModelProviderStore;
import com.inloe.poc.model.ModelProviderTester;
import com.inloe.poc.persistence.TaskPersistence;
import jakarta.validation.Valid;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 模型服务商配置：ADMIN 维护，API Key 只进不出（返回时仅展示尾号）。
 * 任务级覆盖由建任务请求的 modelProviderId/model 字段完成。
 */
@RestController
@RequestMapping("/api/model-providers")
public class ModelProvidersController {

    private final ModelProviderStore store;
    private final ModelProviderTester tester;
    private final TaskPersistence persistence;

    public ModelProvidersController(
            ModelProviderStore store, ModelProviderTester tester, TaskPersistence persistence) {
        this.store = store;
        this.tester = tester;
        this.persistence = persistence;
    }

    @GetMapping
    public Map<String, Object> list(@AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        return Map.of("items", store.list(user.tenantId()));
    }

    @PutMapping("/{providerId}")
    public Map<String, Object> save(@PathVariable String providerId,
            @Valid @RequestBody ModelProviderDtos.SaveRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        if (!providerId.equals(request.providerId())) {
            throw ModelProviderException.badRequest("路径中的服务商标识与请求体不一致");
        }
        Map<String, Object> view = store.save(user.tenantId(), user.userId(), request);
        audit(user, "MODEL_PROVIDER_SAVED", providerId, Map.of(
                "displayName", String.valueOf(view.get("displayName")),
                "apiProtocol", String.valueOf(view.get("apiProtocol")),
                "defaultModel", String.valueOf(view.get("defaultModel")),
                "hasApiKey", Boolean.TRUE.equals(view.get("hasApiKey")),
                "enabled", Boolean.TRUE.equals(view.get("enabled"))));
        return view;
    }

    @DeleteMapping("/{providerId}")
    public Map<String, Object> delete(@PathVariable String providerId,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        store.delete(user.tenantId(), providerId);
        audit(user, "MODEL_PROVIDER_DELETED", providerId, Map.of());
        return Map.of("deleted", true, "providerId", providerId);
    }

    @PostMapping("/{providerId}/default")
    public Map<String, Object> setDefault(@PathVariable String providerId,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        Map<String, Object> view = store.setDefault(user.tenantId(), providerId);
        audit(user, "MODEL_PROVIDER_DEFAULT_CHANGED", providerId, Map.of());
        return view;
    }

    @PostMapping("/{providerId}/fallback")
    public Map<String, Object> toggleFallback(@PathVariable String providerId,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        Map<String, Object> view = store.setFallback(user.tenantId(), providerId);
        audit(user, "MODEL_PROVIDER_FALLBACK_CHANGED", providerId,
                Map.of("isFallback", Boolean.TRUE.equals(view.get("isFallback"))));
        return view;
    }

    @PostMapping("/test")
    public Map<String, Object> test(@Valid @RequestBody ModelProviderDtos.TestRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        return tester.test(user.tenantId(), request);
    }

    private void audit(PilotUserPrincipal user, String action, String object, Map<String, Object> detail) {
        persistence.recordAudit(user.tenantId(), user.userId(), "HUMAN", action, object, detail);
    }

    private void requireAdmin(PilotUserPrincipal user) {
        if (!"ADMIN".equals(user.role())) {
            throw new AccessDeniedException("只有管理员可以维护模型配置");
        }
    }

    @ExceptionHandler(ModelProviderException.class)
    public ResponseEntity<Map<String, Object>> providerError(ModelProviderException e) {
        return ResponseEntity.status(e.status())
                .body(Map.of("error", Map.of("code", e.code(), "message", e.getMessage())));
    }
}
