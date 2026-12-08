package com.inloe.poc.web;

import com.inloe.poc.auth.PilotUserPrincipal;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 审批待办：APPROVER 看本人项目且排除本人创建，ADMIN 可按项目过滤。
 */
@RestController
@RequestMapping("/api/approvals")
public class ApprovalController {

    private final ApprovalService approvals;

    public ApprovalController(ApprovalService approvals) {
        this.approvals = approvals;
    }

    @GetMapping
    public Map<String, Object> list(
            @RequestParam(value = "limit", required = false) Integer limit,
            @RequestParam(value = "projectId", required = false) String projectId,
            @RequestParam(value = "cursor", required = false) String cursor,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return approvals.list(ApprovalQueryParser.parse(limit, projectId, cursor, user), user);
    }

    @ExceptionHandler(ApprovalQueryParser.InvalidQueryException.class)
    public ResponseEntity<Map<String, Object>> invalidQuery(ApprovalQueryParser.InvalidQueryException e) {
        return ResponseEntity.badRequest()
                .body(Map.of("error", Map.of("code", "BAD_REQUEST", "message", e.getMessage())));
    }
}
