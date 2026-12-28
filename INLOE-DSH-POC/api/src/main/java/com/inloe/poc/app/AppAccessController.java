package com.inloe.poc.app;

import com.inloe.poc.auth.PilotUserPrincipal;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 网关代理内部通道：根据应用访问策略与 Inloe 会话判定请求是否可转发到应用 Service。
 * 未登录请求可能携带匿名 Authentication，只有 PilotUserPrincipal 才视为有效登录身份。
 */
@RestController
@RequestMapping("/internal/apps")
public class AppAccessController {

    private final AppService service;

    public AppAccessController(AppService service) {
        this.service = service;
    }

    @GetMapping("/{slug}/proxy-target")
    public Map<String, Object> proxyTarget(@PathVariable String slug, Authentication authentication) {
        PilotUserPrincipal user = null;
        if (authentication != null && authentication.getPrincipal() instanceof PilotUserPrincipal principal) {
            user = principal;
        }
        AppService.ProxyDecision decision = service.proxyTarget(slug, user);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("allowed", decision.allowed());
        body.put("status", decision.status());
        body.put("code", decision.code());
        body.put("message", decision.message());
        if (decision.allowed()) {
            body.put("targetHost", decision.targetHost());
            body.put("accessMode", decision.accessMode());
            body.put("appId", decision.appId());
            body.put("slug", decision.slug());
        }
        return body;
    }
}
