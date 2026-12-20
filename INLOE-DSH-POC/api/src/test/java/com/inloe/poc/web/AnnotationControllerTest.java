package com.inloe.poc.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.inloe.poc.annotation.AnnotationDtos;
import com.inloe.poc.annotation.AnnotationStore;
import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.persistence.TaskPersistence;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;

class AnnotationControllerTest {

    private final AnnotationStore store = mock(AnnotationStore.class);
    private final TaskPersistence persistence = mock(TaskPersistence.class);
    private final AnnotationController controller = new AnnotationController(store, persistence);

    @Test
    void submitterCannotListOrWrite() {
        PilotUserPrincipal submitter = user("SUBMITTER");

        assertThatThrownBy(() -> controller.list(null, null, null, null, null, submitter))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> controller.create(
                new AnnotationDtos.CreateProfileRequest("清单", "ENTERPRISE", null, null, null, null), submitter))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void approverCanReadButCannotWrite() {
        PilotUserPrincipal approver = user("APPROVER");
        when(store.list("tenant_001", null, null, null, 1, 20))
                .thenReturn(Map.of("items", List.of(), "total", 0, "page", 1, "size", 20));

        assertThat(controller.list(null, null, null, null, null, approver))
                .containsEntry("total", 0);
        assertThatThrownBy(() -> controller.replaceItems(
                "ann_1", new AnnotationDtos.ReplaceItemsRequest(List.of()), approver))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void csvExportQuotesCommasAndAudits() {
        PilotUserPrincipal admin = user("ADMIN");
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("group", "禁止情形");
        row.put("clause", "1.4.3（1）");
        row.put("content", "利害关系,可能影响公正");
        row.put("consequence", "禁止投标");
        row.put("keywords", null);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("profileName", "默认模板");
        data.put("version", 3);
        data.put("items", List.of(row));
        when(store.export("tenant_001", "ann_1", 3)).thenReturn(data);

        ResponseEntity<byte[]> response = controller.export("ann_1", 3, "csv", admin);

        String body = new String(response.getBody(), StandardCharsets.UTF_8);
        assertThat(body).startsWith("\uFEFFgroup,clause,content,consequence,keywords");
        assertThat(body).contains("\"利害关系,可能影响公正\"");
        verify(persistence).recordAudit(eq("tenant_001"), eq("usr_admin"), eq("HUMAN"),
                eq("ANNOTATION_EXPORTED"), eq("ann_1"), any());
    }

    @Test
    void approveCallsReviewAndAudits() {
        PilotUserPrincipal admin = user("ADMIN");
        when(store.review("tenant_001", "ann_1", 2, "usr_admin", true, "同意"))
                .thenReturn(Map.of("status", "PUBLISHED"));

        Map<String, Object> result = controller.approve("ann_1", 2,
                new AnnotationDtos.ReviewRequest("同意"), admin);

        assertThat(result).containsEntry("status", "PUBLISHED");
        verify(persistence).recordAudit(eq("tenant_001"), eq("usr_admin"), eq("HUMAN"),
                eq("ANNOTATION_VERSION_APPROVED"), eq("ann_1"), any());
    }

    @Test
    void setAndClearDefaultRequireAdminAndAudit() {
        PilotUserPrincipal admin = user("ADMIN");
        when(store.setDefault("tenant_001", "ann_1", true))
                .thenReturn(Map.of("profileId", "ann_1", "isDefault", true));

        assertThat(controller.setDefault("ann_1", admin)).containsEntry("isDefault", true);
        verify(persistence).recordAudit(eq("tenant_001"), eq("usr_admin"), eq("HUMAN"),
                eq("ANNOTATION_DEFAULT_CHANGED"), eq("ann_1"),
                org.mockito.ArgumentMatchers.argThat(detail -> Boolean.TRUE.equals(detail.get("isDefault"))));

        assertThatThrownBy(() -> controller.clearDefault("ann_1", user("APPROVER")))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void projectBindingRoutesRequireRolesAndAudit() {
        PilotUserPrincipal admin = user("ADMIN");
        when(store.getProjectBinding("tenant_001", "project_001"))
                .thenReturn(Map.of("projectId", "project_001", "profileId", "ann_1"));
        when(store.setProjectBinding("tenant_001", "project_001", "ann_1", "usr_admin"))
                .thenReturn(Map.of("projectId", "project_001", "profileId", "ann_1"));
        when(store.clearProjectBinding("tenant_001", "project_001"))
                .thenReturn(Map.of("projectId", "project_001"));

        assertThat(controller.projectBinding("project_001", user("APPROVER")))
                .containsEntry("profileId", "ann_1");
        assertThat(controller.setProjectBinding("project_001",
                new AnnotationDtos.ProjectBindingRequest("ann_1"), admin))
                .containsEntry("profileId", "ann_1");
        assertThat(controller.clearProjectBinding("project_001", admin))
                .containsEntry("projectId", "project_001");

        verify(persistence).recordAudit(eq("tenant_001"), eq("usr_admin"), eq("HUMAN"),
                eq("ANNOTATION_PROJECT_BINDING_SET"), eq("project_001"), any());
        verify(persistence).recordAudit(eq("tenant_001"), eq("usr_admin"), eq("HUMAN"),
                eq("ANNOTATION_PROJECT_BINDING_CLEARED"), eq("project_001"), any());
        assertThatThrownBy(() -> controller.setProjectBinding("project_001",
                new AnnotationDtos.ProjectBindingRequest("ann_1"), user("APPROVER")))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void createPassesAmountRangeToStore() {
        PilotUserPrincipal admin = user("ADMIN");
        when(store.create("tenant_001", "usr_admin", "中额清单", "ENTERPRISE", null, null,
                new java.math.BigDecimal("500000"), new java.math.BigDecimal("2000000")))
                .thenReturn(Map.of("profileId", "ann_2", "minAmount", 500000, "maxAmount", 2000000));

        Map<String, Object> created = controller.create(new AnnotationDtos.CreateProfileRequest(
                "中额清单", "ENTERPRISE", null, null,
                new java.math.BigDecimal("500000"), new java.math.BigDecimal("2000000")), admin).getBody();

        assertThat(created).containsEntry("profileId", "ann_2");
    }

    private PilotUserPrincipal user(String role) {
        String id = "ADMIN".equals(role) ? "usr_admin" : "usr_" + role.toLowerCase();
        return new PilotUserPrincipal(id, id, "", id, "tenant_001", "project_001", role, true, null);
    }
}
