package com.inloe.poc.menu;

import com.inloe.poc.auth.PilotUserPrincipal;
import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 菜单显隐配置 API（看板#64）：GET 全员读显隐，PUT 仅管理员开关。 */
@RestController
@RequestMapping("/api/menu-visibility")
public class MenuVisibilityController {
    private final MenuVisibilityService svc;
    public MenuVisibilityController(MenuVisibilityService svc) { this.svc = svc; }

    public record SetRequest(Boolean visible) {}

    @GetMapping
    public List<Map<String, Object>> list(@AuthenticationPrincipal PilotUserPrincipal u) {
        return svc.list(u);
    }

    @PutMapping("/{key}")
    public Map<String, Object> set(@AuthenticationPrincipal PilotUserPrincipal u,
                                   @PathVariable String key, @RequestBody SetRequest req) {
        if (req == null || req.visible() == null)
            throw new IllegalArgumentException("visible 必填");
        return svc.setVisible(u, key, req.visible());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> bad(IllegalArgumentException e) {
        return ResponseEntity.badRequest()
                .body(Map.of("code", "MENU_INVALID", "message", e.getMessage()));
    }
}
