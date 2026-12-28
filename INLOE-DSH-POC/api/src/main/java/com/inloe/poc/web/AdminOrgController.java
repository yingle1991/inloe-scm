package com.inloe.poc.web;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.org.Org;
import com.inloe.poc.org.OrgException;
import com.inloe.poc.org.OrgRepository;
import com.inloe.poc.persistence.TaskPersistence;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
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
 * 管理端组织机构 JSON 接口：仅 ADMIN 可维护，校验与审计动作和 SSR 表单保持一致。
 */
@RestController
@RequestMapping("/api/admin/orgs")
public class AdminOrgController {

    private final OrgRepository orgs;
    private final TaskPersistence persistence;

    public AdminOrgController(OrgRepository orgs, TaskPersistence persistence) {
        this.orgs = orgs;
        this.persistence = persistence;
    }

    public record CreateRequest(String parentId, String code, String name, Integer sortNo) {
    }

    public record UpdateRequest(String parentId, String name, Integer sortNo, String status) {
    }

    @GetMapping
    public Map<String, Object> list(@AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        orgs.ensureRoot(user.tenantId());
        List<Org> orgList = orgs.list(user.tenantId());
        Map<String, Long> counts = orgs.userCounts(user.tenantId());
        List<Map<String, Object>> views = new ArrayList<>(orgList.size());
        for (Org org : orgList) {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("orgId", org.orgId());
            view.put("parentId", org.parentId());
            view.put("code", org.code());
            view.put("name", org.name());
            view.put("depth", org.depth());
            view.put("sortNo", org.sortNo());
            view.put("status", org.status());
            view.put("userCount", counts.getOrDefault(org.orgId(), 0L));
            view.put("createdAt", org.createdAt() == null ? null : org.createdAt().toString());
            views.add(view);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("orgs", views);
        return result;
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> create(
            @RequestBody CreateRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        orgs.ensureRoot(user.tenantId());
        String name = requiredText(request.name(), "组织名称", 128);
        String code = requiredText(request.code(), "组织编码", 64);
        String parentId = trimToNull(request.parentId());
        int sortNo = parseSort(request.sortNo());
        if (orgs.findByCode(user.tenantId(), code).isPresent()) {
            throw new OrgException("组织编码已存在");
        }
        Org created;
        try {
            created = orgs.create(user.tenantId(), parentId, code, name, sortNo);
        } catch (DuplicateKeyException e) {
            throw new OrgException("组织编码已存在");
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("name", created.name());
        detail.put("code", created.code());
        detail.put("parentId", created.parentId() == null ? "" : created.parentId());
        audit(user, "ORG_CREATED", created.orgId(), detail);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("orgId", created.orgId());
        return ResponseEntity.status(HttpStatus.CREATED).body(body);
    }

    @PutMapping("/{orgId}")
    public Map<String, Object> update(
            @PathVariable String orgId,
            @RequestBody UpdateRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        String name = requiredText(request.name(), "组织名称", 128);
        String status = normalizeStatus(request.status());
        int sortNo = parseSort(request.sortNo());
        String parentId = trimToNull(request.parentId());
        orgs.update(user.tenantId(), orgId, parentId, name, sortNo, status);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("name", name);
        detail.put("status", status);
        detail.put("parentId", parentId == null ? "" : parentId);
        audit(user, "ORG_UPDATED", orgId, detail);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("updated", true);
        body.put("orgId", orgId);
        return body;
    }

    @DeleteMapping("/{orgId}")
    public Map<String, Object> delete(
            @PathVariable String orgId,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        orgs.delete(user.tenantId(), orgId);
        audit(user, "ORG_DELETED", orgId, Map.of());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("deleted", true);
        body.put("orgId", orgId);
        return body;
    }

    private void audit(PilotUserPrincipal user, String action, String object, Map<String, Object> detail) {
        persistence.recordAudit(user.tenantId(), user.userId(), "HUMAN", action, object, detail);
    }

    private void requireAdmin(PilotUserPrincipal user) {
        if (!"ADMIN".equals(user.role())) {
            throw new AccessDeniedException("组织机构仅管理员可维护");
        }
    }

    private static String requiredText(String value, String label, int max) {
        String text = value == null ? "" : value.trim();
        if (text.isEmpty()) {
            throw new OrgException(label + "不能为空");
        }
        if (text.length() > max) {
            throw new OrgException(label + "过长（最多 " + max + " 字符）");
        }
        return text;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String text = value.trim();
        return text.isEmpty() ? null : text;
    }

    private static int parseSort(Integer value) {
        if (value == null) {
            return 0;
        }
        return Math.min(9999, Math.max(0, value));
    }

    private static String normalizeStatus(String value) {
        String text = trimToNull(value);
        String status = text == null ? "ACTIVE" : text.toUpperCase();
        if (!"ACTIVE".equals(status) && !"DISABLED".equals(status)) {
            throw new OrgException("状态只能是 ACTIVE 或 DISABLED");
        }
        return status;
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
