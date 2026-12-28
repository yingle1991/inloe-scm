package com.inloe.poc.web;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.bid.BidProjectRepository;
import com.inloe.poc.bid.BidProjectSummary;
import com.inloe.poc.org.Org;
import com.inloe.poc.org.OrgException;
import com.inloe.poc.org.OrgRepository;
import com.inloe.poc.org.UserAdminService;
import com.inloe.poc.persistence.TaskPersistence;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理端用户管理 JSON 接口：仅 ADMIN 可维护，校验与审计动作和 SSR 表单保持一致。
 */
@RestController
@RequestMapping("/api/admin/users")
public class AdminUserController {

    private static final List<String> ROLE_ORDER =
            List.of("SUBMITTER", "APPROVER", "ANALYST", "SUPPLIER", "ADMIN");

    private final UserAdminService userAdmin;
    private final OrgRepository orgs;
    private final BidProjectRepository projects;
    private final TaskPersistence persistence;

    public AdminUserController(UserAdminService userAdmin, OrgRepository orgs,
            BidProjectRepository projects, TaskPersistence persistence) {
        this.userAdmin = userAdmin;
        this.orgs = orgs;
        this.projects = projects;
        this.persistence = persistence;
    }

    @GetMapping
    public Map<String, Object> list(@AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        orgs.ensureRoot(user.tenantId());
        List<Org> orgList = orgs.list(user.tenantId());
        List<Map<String, Object>> orgViews = new ArrayList<>(orgList.size());
        for (Org org : orgList) {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("orgId", org.orgId());
            view.put("parentId", org.parentId());
            view.put("code", org.code());
            view.put("name", org.name());
            view.put("depth", org.depth());
            view.put("status", org.status());
            orgViews.add(view);
        }
        List<BidProjectSummary> projectList = projects.listSummaries(user.tenantId(), 200);
        List<Map<String, Object>> projectViews = new ArrayList<>();
        if (projectList != null) {
            for (BidProjectSummary summary : projectList) {
                if (!"BIDDER".equalsIgnoreCase(summary.project().bidderRole())) {
                    continue;
                }
                Map<String, Object> view = new LinkedHashMap<>();
                view.put("projectId", summary.project().projectId());
                view.put("name", summary.project().name());
                view.put("code", summary.project().code());
                view.put("bidderRole", summary.project().bidderRole());
                view.put("stage", summary.project().stage());
                projectViews.add(view);
            }
        }
        List<Map<String, Object>> roleViews = new ArrayList<>(ROLE_ORDER.size());
        for (String role : ROLE_ORDER) {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("value", role);
            view.put("label", roleLabel(role));
            roleViews.add(view);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("users", userAdmin.list(user.tenantId()));
        result.put("orgs", orgViews);
        result.put("projects", projectViews);
        result.put("roles", roleViews);
        result.put("currentUserId", user.userId());
        return result;
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> create(
            @RequestBody UserAdminService.CreateRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        String userId = userAdmin.create(user.tenantId(), request);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("username", str(request.username()));
        detail.put("role", str(request.role()));
        detail.put("orgId", str(request.orgId()));
        audit(user, "USER_CREATED", userId, detail);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("userId", userId);
        return ResponseEntity.status(HttpStatus.CREATED).body(body);
    }

    @PutMapping("/{userId}")
    public Map<String, Object> update(
            @PathVariable String userId,
            @RequestBody UserAdminService.UpdateRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        userAdmin.update(user.tenantId(), user.userId(), userId, request);
        List<String> grants = request.grants() == null ? List.of() : request.grants();
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("role", str(request.role()));
        detail.put("orgId", str(request.orgId()));
        detail.put("status", str(request.status()));
        detail.put("grants", grants.size());
        detail.put("passwordReset", request.newPassword() != null && !request.newPassword().isBlank());
        audit(user, "USER_UPDATED", userId, detail);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("updated", true);
        body.put("userId", userId);
        return body;
    }

    @PostMapping("/{userId}/status")
    public Map<String, Object> setStatus(
            @PathVariable String userId,
            @RequestBody StatusRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        String status = request == null || request.status() == null
                ? null : request.status().trim().toUpperCase();
        userAdmin.setStatus(user.tenantId(), user.userId(), userId, status);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("status", status == null ? "" : status);
        audit(user, "USER_STATUS_CHANGED", userId, detail);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("updated", true);
        body.put("userId", userId);
        body.put("status", status);
        return body;
    }

    public record StatusRequest(String status) {
    }

    private void audit(PilotUserPrincipal user, String action, String object, Map<String, Object> detail) {
        persistence.recordAudit(user.tenantId(), user.userId(), "HUMAN", action, object, detail);
    }

    private void requireAdmin(PilotUserPrincipal user) {
        if (!"ADMIN".equals(user.role())) {
            throw new AccessDeniedException("用户管理仅管理员可维护");
        }
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static String roleLabel(String role) {
        return switch (role) {
            case "ADMIN" -> "管理员";
            case "SUBMITTER" -> "提交人";
            case "APPROVER" -> "审批人";
            case "ANALYST" -> "分析员";
            case "SUPPLIER" -> "供应商";
            default -> role;
        };
    }

    @ExceptionHandler(OrgException.class)
    public ResponseEntity<Map<String, Object>> orgError(OrgException e) {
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
