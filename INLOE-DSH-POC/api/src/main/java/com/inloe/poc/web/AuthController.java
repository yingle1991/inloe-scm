package com.inloe.poc.web;

import com.inloe.poc.auth.PilotUserPrincipal;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    @GetMapping("/me")
    public Map<String, Object> me(@AuthenticationPrincipal PilotUserPrincipal user) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("userId", user.userId());
        body.put("username", user.username());
        body.put("displayName", user.displayName());
        body.put("tenantId", user.tenantId());
        body.put("projectId", user.projectId());
        body.put("role", user.role());
        return body;
    }

    @GetMapping("/csrf")
    public Map<String, Object> csrf(CsrfToken token) {
        return Map.of(
                "token", token.getToken(),
                "headerName", token.getHeaderName(),
                "parameterName", token.getParameterName());
    }
}
