package com.inloe.poc.web;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.persistence.TaskPersistence;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** 品牌文案配置：公开读取供登录页/管理端渲染，仅 ADMIN 可修改并记录审计。 */
@RestController
public class BrandingController {

    private final BrandingStore store;
    private final TaskPersistence persistence;

    public BrandingController(BrandingStore store, TaskPersistence persistence) {
        this.store = store;
        this.persistence = persistence;
    }

    public record SaveRequest(
            String brandName,
            String logoText,
            String brandSubtitle,
            String loginTitle,
            String loginSubtitle,
            String documentTitle) {
    }

    @GetMapping("/api/branding")
    public ResponseEntity<Map<String, Object>> publicBranding() {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(toView(store.get()));
    }

    @GetMapping("/api/admin/branding")
    public Map<String, Object> adminBranding(@AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        return toView(store.get());
    }

    @PutMapping("/api/admin/branding")
    public Map<String, Object> save(
            @RequestBody SaveRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        String brandName = requiredText(request.brandName(), "品牌名称", 64);
        String logoText = requiredText(request.logoText(), "Logo 文字", 16);
        String brandSubtitle = optionalText(request.brandSubtitle(), "侧边栏副标题", 64);
        String loginTitle = requiredText(request.loginTitle(), "登录页标题", 64);
        String loginSubtitle = optionalText(request.loginSubtitle(), "登录页副标题", 128);
        String documentTitle = optionalText(request.documentTitle(), "浏览器标题", 128);

        BrandingStore.Branding saved = store.save(
                brandName, logoText, brandSubtitle, loginTitle, loginSubtitle, documentTitle, user.userId());
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("brandName", saved.brandName());
        detail.put("logoText", saved.logoText());
        detail.put("brandSubtitle", saved.brandSubtitle());
        detail.put("loginTitle", saved.loginTitle());
        detail.put("loginSubtitle", saved.loginSubtitle());
        detail.put("documentTitle", saved.documentTitle());
        persistence.recordAudit(user.tenantId(), user.userId(), "HUMAN", "BRANDING_UPDATED",
                "inloe_system_branding", detail);
        return toView(saved);
    }

    private static Map<String, Object> toView(BrandingStore.Branding branding) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("brandName", branding.brandName());
        view.put("logoText", branding.logoText());
        view.put("brandSubtitle", branding.brandSubtitle());
        view.put("loginTitle", branding.loginTitle());
        view.put("loginSubtitle", branding.loginSubtitle());
        view.put("documentTitle", branding.documentTitle());
        view.put("updatedBy", branding.updatedBy());
        view.put("updatedAt", branding.updatedAt() == null ? null : branding.updatedAt().toString());
        return view;
    }

    private static void requireAdmin(PilotUserPrincipal user) {
        if (!"ADMIN".equals(user.role())) {
            throw new AccessDeniedException("品牌配置仅管理员可维护");
        }
    }

    private static String requiredText(String value, String label, int max) {
        String text = optionalText(value, label, max);
        if (text.isEmpty()) {
            throw new BrandingException(label + "不能为空");
        }
        return text;
    }

    private static String optionalText(String value, String label, int max) {
        String text = value == null ? "" : value.trim();
        if (text.length() > max) {
            throw new BrandingException(label + "过长（最多 " + max + " 字符）");
        }
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch < 0x20 || ch == 0x7f) {
                throw new BrandingException(label + "不能包含控制字符");
            }
        }
        return text;
    }

    public static class BrandingException extends RuntimeException {
        public BrandingException(String message) {
            super(message);
        }
    }

    @ExceptionHandler(BrandingException.class)
    public ResponseEntity<Map<String, Object>> badRequest(BrandingException e) {
        return ResponseEntity.badRequest()
                .body(Map.of("error", Map.of("code", "BAD_REQUEST", "message", e.getMessage())));
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<Map<String, Object>> denied(AccessDeniedException e) {
        String message = e.getMessage() == null || e.getMessage().isBlank() ? "无权访问该资源" : e.getMessage();
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(Map.of("error", Map.of("code", "FORBIDDEN", "message", message)));
    }
}
