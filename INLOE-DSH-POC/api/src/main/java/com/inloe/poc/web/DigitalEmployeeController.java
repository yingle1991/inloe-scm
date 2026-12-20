package com.inloe.poc.web;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.gateway.AgentGatewayClient;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 数字员工能力目录：透传网关注册表，供管理端展示并选择行业方案/标书审查数字员工。 */
@RestController
@RequestMapping("/api/digital-employees")
public class DigitalEmployeeController {

    private final AgentGatewayClient gateway;

    public DigitalEmployeeController(AgentGatewayClient gateway) {
        this.gateway = gateway;
    }

    @GetMapping
    public ResponseEntity<Map<String, Object>> list(@AuthenticationPrincipal PilotUserPrincipal user) {
        Map<String, Object> response = gateway.listProfiles(user.tenantId());
        Object profiles = response == null ? null : response.get("profiles");
        if (!(profiles instanceof List<?> list)) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                    .body(Map.of("error", Map.of(
                            "code", "GW_BAD_RESPONSE",
                            "message", "网关能力目录响应缺少 profiles")));
        }
        return ResponseEntity.ok(Map.of("profiles", list));
    }
}
