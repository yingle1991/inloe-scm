package com.inloe.poc.web;

import com.inloe.poc.annotation.AnnotationDtos;
import com.inloe.poc.annotation.AnnotationException;
import com.inloe.poc.annotation.AnnotationStore;
import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.persistence.TaskPersistence;
import jakarta.validation.Valid;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 企业标注清单维护：ADMIN 可写，ADMIN/APPROVER 可读；发布与审核均写审计。
 * 企业清单提交即发布，集团清单进入待审（由集团负责人审核）。
 */
@RestController
@RequestMapping("/api/annotations")
public class AnnotationController {

    private final AnnotationStore store;
    private final TaskPersistence persistence;

    public AnnotationController(AnnotationStore store, TaskPersistence persistence) {
        this.store = store;
        this.persistence = persistence;
    }

    @GetMapping
    public Map<String, Object> list(
            @RequestParam(value = "scope", required = false) String scope,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "size", required = false) Integer size,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireReader(user);
        int p = page == null || page < 1 ? 1 : page;
        int s = size == null || size < 1 || size > 100 ? 20 : size;
        return store.list(user.tenantId(), scope, status, keyword, p, s);
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> create(
            @Valid @RequestBody AnnotationDtos.CreateProfileRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        Map<String, Object> created = store.create(user.tenantId(), user.userId(), request.name(),
                request.scopeLevel(), request.description(), request.copyFromId(),
                request.minAmount(), request.maxAmount());
        audit(user, "ANNOTATION_PROFILE_CREATED", created.get("profileId").toString(), Map.of(
                "name", request.name(),
                "scopeLevel", request.scopeLevel(),
                "copyFromId", request.copyFromId() == null ? "" : request.copyFromId()));
        return ResponseEntity.status(201).body(created);
    }

    @GetMapping("/{profileId}")
    public Map<String, Object> detail(
            @PathVariable String profileId,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireReader(user);
        return store.detail(user.tenantId(), profileId);
    }

    @PutMapping("/{profileId}")
    public Map<String, Object> update(
            @PathVariable String profileId,
            @Valid @RequestBody AnnotationDtos.UpdateProfileRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        Map<String, Object> updated = store.updateMeta(user.tenantId(), profileId, request.name(),
                request.description(), request.status(), request.minAmount(), request.maxAmount(), true);
        audit(user, "ANNOTATION_PROFILE_UPDATED", profileId, Map.of(
                "name", request.name() == null ? "" : request.name(),
                "status", request.status() == null ? "" : request.status()));
        if (request.items() != null) {
            store.replaceItems(user.tenantId(), profileId, request.items());
            audit(user, "ANNOTATION_ITEMS_REPLACED", profileId, Map.of("count", request.items().size()));
        }
        return store.detail(user.tenantId(), profileId);
    }

    @PatchMapping("/{profileId}/status")
    public Map<String, Object> status(
            @PathVariable String profileId,
            @Valid @RequestBody AnnotationDtos.StatusRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        Map<String, Object> updated = store.updateMeta(user.tenantId(), profileId, null, null,
                request.status());
        audit(user, "ANNOTATION_STATUS_CHANGED", profileId, Map.of("status", request.status()));
        return updated;
    }

    @GetMapping("/{profileId}/items")
    public List<Map<String, Object>> items(
            @PathVariable String profileId,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireReader(user);
        return store.items(user.tenantId(), profileId);
    }

    @PutMapping("/{profileId}/items")
    public List<Map<String, Object>> replaceItems(
            @PathVariable String profileId,
            @Valid @RequestBody AnnotationDtos.ReplaceItemsRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        List<Map<String, Object>> items = store.replaceItems(user.tenantId(), profileId, request.items());
        audit(user, "ANNOTATION_ITEMS_REPLACED", profileId, Map.of("count", items.size()));
        return items;
    }

    @PostMapping("/{profileId}/publish")
    public Map<String, Object> publish(
            @PathVariable String profileId,
            @Valid @RequestBody AnnotationDtos.PublishRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        Map<String, Object> result = store.publish(user.tenantId(), profileId, user.userId(),
                request.changeNote());
        audit(user, "REVIEWING".equals(result.get("status"))
                ? "ANNOTATION_VERSION_SUBMITTED" : "ANNOTATION_VERSION_PUBLISHED",
                profileId, result);
        return result;
    }

    @PostMapping("/{profileId}/versions/{versionNo}/approve")
    public Map<String, Object> approve(
            @PathVariable String profileId,
            @PathVariable int versionNo,
            @Valid @RequestBody(required = false) AnnotationDtos.ReviewRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return review(profileId, versionNo, true, request, user);
    }

    @PostMapping("/{profileId}/versions/{versionNo}/reject")
    public Map<String, Object> reject(
            @PathVariable String profileId,
            @PathVariable int versionNo,
            @Valid @RequestBody(required = false) AnnotationDtos.ReviewRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return review(profileId, versionNo, false, request, user);
    }

    @GetMapping("/{profileId}/versions")
    public List<Map<String, Object>> versions(
            @PathVariable String profileId,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireReader(user);
        return store.versions(user.tenantId(), profileId);
    }

    @GetMapping("/{profileId}/versions/{versionNo}")
    public Map<String, Object> version(
            @PathVariable String profileId,
            @PathVariable int versionNo,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireReader(user);
        return store.snapshot(user.tenantId(), profileId, versionNo);
    }

    @PostMapping("/{profileId}/versions/{versionNo}/restore")
    public List<Map<String, Object>> restore(
            @PathVariable String profileId,
            @PathVariable int versionNo,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        List<Map<String, Object>> items = store.restore(user.tenantId(), profileId, versionNo);
        audit(user, "ANNOTATION_VERSION_RESTORED", profileId, Map.of(
                "version", versionNo, "count", items.size()));
        return items;
    }

    @PostMapping("/{profileId}/default")
    public Map<String, Object> setDefault(
            @PathVariable String profileId,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return changeDefault(profileId, true, user);
    }

    @DeleteMapping("/{profileId}/default")
    public Map<String, Object> clearDefault(
            @PathVariable String profileId,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return changeDefault(profileId, false, user);
    }

    private Map<String, Object> changeDefault(String profileId, boolean isDefault, PilotUserPrincipal user) {
        requireAdmin(user);
        Map<String, Object> updated = store.setDefault(user.tenantId(), profileId, isDefault);
        audit(user, "ANNOTATION_DEFAULT_CHANGED", profileId, Map.of("isDefault", isDefault));
        return updated;
    }

    @PostMapping("/import")
    public ResponseEntity<Map<String, Object>> importProfile(
            @Valid @RequestBody AnnotationDtos.ImportRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        Map<String, Object> created = store.createWithItems(user.tenantId(), user.userId(),
                request.name(), request.scopeLevel(), request.content(), request.format(),
                request.minAmount(), request.maxAmount());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) created.get("items");
        audit(user, "ANNOTATION_IMPORTED", created.get("profileId").toString(), Map.of(
                "format", request.format(), "count", items == null ? 0 : items.size()));
        return ResponseEntity.status(201).body(created);
    }

    @GetMapping("/project-bindings/{projectId}")
    public Map<String, Object> projectBinding(
            @PathVariable String projectId,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireReader(user);
        return store.getProjectBinding(user.tenantId(), projectId);
    }

    @PutMapping("/project-bindings/{projectId}")
    public Map<String, Object> setProjectBinding(
            @PathVariable String projectId,
            @Valid @RequestBody AnnotationDtos.ProjectBindingRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        Map<String, Object> binding = store.setProjectBinding(user.tenantId(), projectId,
                request.profileId(), user.userId());
        audit(user, "ANNOTATION_PROJECT_BINDING_SET", projectId,
                Map.of("profileId", request.profileId()));
        return binding;
    }

    @DeleteMapping("/project-bindings/{projectId}")
    public Map<String, Object> clearProjectBinding(
            @PathVariable String projectId,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        Map<String, Object> binding = store.clearProjectBinding(user.tenantId(), projectId);
        audit(user, "ANNOTATION_PROJECT_BINDING_CLEARED", projectId, Map.of());
        return binding;
    }

    @GetMapping("/{profileId}/export")
    public ResponseEntity<byte[]> export(
            @PathVariable String profileId,
            @RequestParam(value = "version", required = false) Integer version,
            @RequestParam(value = "format", required = false, defaultValue = "csv") String format,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireReader(user);
        Map<String, Object> data = store.export(user.tenantId(), profileId, version);
        boolean markdown = "md".equalsIgnoreCase(format) || "markdown".equalsIgnoreCase(format);
        String body = markdown ? toMarkdown(data) : toCsv(data);
        String safeId = profileId.replaceAll("[^A-Za-z0-9_-]", "_");
        String suffix = version == null ? "draft" : "v" + version;
        audit(user, "ANNOTATION_EXPORTED", profileId, Map.of(
                "format", markdown ? "md" : "csv", "version", version == null ? "draft" : version));
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"annotation_" + safeId + "_" + suffix
                                + (markdown ? ".md" : ".csv") + "\"")
                .contentType(markdown
                        ? new MediaType("text", "markdown", StandardCharsets.UTF_8)
                        : new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(("\ufeff" + body).getBytes(StandardCharsets.UTF_8));
    }

    private Map<String, Object> review(String profileId, int versionNo, boolean approve,
            AnnotationDtos.ReviewRequest request, PilotUserPrincipal user) {
        requireAdmin(user);
        Map<String, Object> result = store.review(user.tenantId(), profileId, versionNo,
                user.userId(), approve, request == null ? null : request.comment());
        audit(user, approve ? "ANNOTATION_VERSION_APPROVED" : "ANNOTATION_VERSION_REJECTED",
                profileId, Map.of("version", versionNo,
                        "comment", request == null || request.comment() == null ? "" : request.comment()));
        return result;
    }

    private void audit(PilotUserPrincipal user, String action, String object, Map<String, Object> detail) {
        persistence.recordAudit(user.tenantId(), user.userId(), "HUMAN", action, object, detail);
    }

    private void requireReader(PilotUserPrincipal user) {
        if (!"ADMIN".equals(user.role()) && !"APPROVER".equals(user.role())) {
            throw new AccessDeniedException("只有管理员或审批人可以查看标注清单");
        }
    }

    private void requireAdmin(PilotUserPrincipal user) {
        if (!"ADMIN".equals(user.role())) {
            throw new AccessDeniedException("只有管理员可以维护标注清单");
        }
    }

    private String toCsv(Map<String, Object> data) {
        StringBuilder sb = new StringBuilder("group,clause,content,consequence,keywords\n");
        for (Map<String, Object> item : itemsOf(data)) {
            sb.append(csv(item.get("group"))).append(',')
                    .append(csv(item.get("clause"))).append(',')
                    .append(csv(item.get("content"))).append(',')
                    .append(csv(item.get("consequence"))).append(',')
                    .append(csv(item.get("keywords"))).append('\n');
        }
        return sb.toString();
    }

    private String toMarkdown(Map<String, Object> data) {
        StringBuilder sb = new StringBuilder();
        sb.append("# ").append(data.getOrDefault("profileName", "标注清单")).append('\n');
        if (data.get("version") != null) {
            sb.append("\n版本 v").append(data.get("version")).append('\n');
        }
        String group = null;
        int index = 0;
        for (Map<String, Object> item : itemsOf(data)) {
            String g = String.valueOf(item.get("group"));
            if (!g.equals(group)) {
                group = g;
                sb.append("\n## ").append(g).append("\n\n");
                sb.append("| # | 条款 | 原文 | 后果类型 |\n|---|---|---|---|\n");
            }
            index++;
            sb.append("| ").append(index).append(" | ")
                    .append(md(item.get("clause"))).append(" | ")
                    .append(md(item.get("content"))).append(" | ")
                    .append(md(item.get("consequence"))).append(" |\n");
        }
        return sb.toString();
    }

    private List<Map<String, Object>> itemsOf(Map<String, Object> data) {
        Object items = data.get("items");
        if (!(items instanceof List<?> list)) {
            return List.of();
        }
        List<Map<String, Object>> result = new ArrayList<>(list.size());
        for (Object item : list) {
            if (item instanceof Map<?, ?> map) {
                Map<String, Object> row = new LinkedHashMap<>();
                map.forEach((k, v) -> row.put(String.valueOf(k), v));
                result.add(row);
            }
        }
        return result;
    }

    private String csv(Object value) {
        String text = value == null ? "" : String.valueOf(value);
        return text.contains(",") || text.contains("\"") || text.contains("\n")
                ? "\"" + text.replace("\"", "\"\"") + "\""
                : text;
    }

    private String md(Object value) {
        return value == null ? "" : String.valueOf(value).replace("|", "\\|").replace("\n", " ");
    }

    @ExceptionHandler(AnnotationException.class)
    public ResponseEntity<Map<String, Object>> annotationError(AnnotationException e) {
        return ResponseEntity.status(e.status())
                .body(Map.of("error", Map.of("code", e.code(), "message", e.getMessage())));
    }
}
