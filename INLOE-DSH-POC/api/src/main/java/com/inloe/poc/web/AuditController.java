package com.inloe.poc.web;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.persistence.AuditPage;
import com.inloe.poc.persistence.TaskPersistence;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 审计查询：管理员查本租户全部，其他角色仅本人；detail 原样返回 JSON。
 */
@RestController
@RequestMapping("/api/audit")
public class AuditController {

    private final TaskPersistence persistence;

    public AuditController(TaskPersistence persistence) {
        this.persistence = persistence;
    }

    @GetMapping
    public AuditPage list(
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "size", required = false) Integer size,
            @RequestParam(value = "actor", required = false) String actor,
            @RequestParam(value = "action", required = false) String action,
            @RequestParam(value = "object", required = false) String object,
            @RequestParam(value = "from", required = false) String from,
            @RequestParam(value = "to", required = false) String to,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return persistence.queryAudit(
                AuditQueryParser.parse(page, size, actor, action, object, from, to, user));
    }

    @ExceptionHandler(AuditQueryParser.InvalidQueryException.class)
    public ResponseEntity<Map<String, Object>> invalidQuery(AuditQueryParser.InvalidQueryException e) {
        return ResponseEntity.badRequest()
                .body(Map.of("error", Map.of("code", "BAD_REQUEST", "message", e.getMessage())));
    }
}
