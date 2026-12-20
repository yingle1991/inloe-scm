package com.inloe.poc.ask;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AskActionsTest {

    @Test
    void adminGetsUploadActionWithProjectRouteAndServerLabel() {
        List<Map<String, Object>> actions = AskActions.resolve(List.of(
                Map.of("type", "navigate", "target", "bid.documents.upload",
                        "label", "模型伪造文案", "url", "https://evil.example/")),
                "ADMIN", "project_001");

        assertThat(actions).containsExactly(Map.of(
                "type", "navigate",
                "target", "bid.documents.upload",
                "label", "打开项目文件上传入口",
                "url", "/workbench/bid/documents?projectId=project_001#bid-upload"));
    }

    @Test
    void analystCannotReceiveUploadOrMaterialsButCanReceiveHrAndDocuments() {
        assertThat(AskActions.resolve(List.of(
                Map.of("type", "navigate", "target", "bid.documents.upload"),
                Map.of("type", "navigate", "target", "materials.enterprise"),
                Map.of("type", "navigate", "target", "bid.writing"),
                Map.of("type", "navigate", "target", "bid.documents.list"),
                Map.of("type", "navigate", "target", "hr.workbench")),
                "ANALYST", "project_001"))
                .extracting(item -> item.get("target"))
                .containsExactly("bid.documents.list", "hr.workbench");
    }

    @Test
    void approvalsEntryOnlyForAdminAndApprover() {
        assertThat(AskActions.resolve(List.of(
                Map.of("type", "navigate", "target", "approvals.list")),
                "APPROVER", "project_001"))
                .containsExactly(Map.of("type", "navigate", "target", "approvals.list",
                        "label", "打开审批待办", "url", "/workbench/approvals"));
        for (String role : List.of("ANALYST", "SUBMITTER", "SUPPLIER")) {
            assertThat(AskActions.resolve(List.of(
                    Map.of("type", "navigate", "target", "approvals.list")), role, "project_001"))
                    .isEmpty();
        }
    }

    @Test
    void supplierGetsMaterialsAndDocumentsButNotHrOrApprovals() {
        assertThat(AskActions.resolve(List.of(
                Map.of("type", "navigate", "target", "materials.enterprise"),
                Map.of("type", "navigate", "target", "hr.workbench"),
                Map.of("type", "navigate", "target", "approvals.list"),
                Map.of("type", "navigate", "target", "bid.documents.list")),
                "SUPPLIER", "project_001"))
                .extracting(item -> item.get("target"))
                .containsExactly("materials.enterprise", "bid.documents.list");
    }

    @Test
    void forgedTypeTargetUrlDuplicateAndOverflowAreDropped() {
        List<Map<String, Object>> actions = AskActions.resolve(List.of(
                Map.of("type", "open", "target", "bid.documents.list"),
                Map.of("type", "navigate", "target", "https://evil.example/"),
                Map.of("type", "navigate", "target", "/workbench/bid/documents"),
                Map.of("type", "navigate", "target", "bid.precheck"),
                Map.of("type", "navigate", "target", "bid.precheck"),
                Map.of("type", "navigate", "target", "bid.findings"),
                Map.of("type", "navigate", "target", "bid.scoring"),
                Map.of("type", "navigate", "target", "bid.artifacts")),
                "ADMIN", "project_001");

        assertThat(actions).extracting(item -> item.get("target"))
                .containsExactly("bid.precheck", "bid.findings", "bid.scoring");
    }

    @Test
    void matrixAvailableToAllProjectRolesAndWorkflowDeniedToSupplier() {
        assertThat(AskActions.resolve(List.of(
                Map.of("type", "navigate", "target", "bid.matrix"),
                Map.of("type", "navigate", "target", "bid.workflow")),
                "ANALYST", "project_001"))
                .extracting(item -> item.get("url"))
                .containsExactly(
                        "/workbench/bid/matrix?projectId=project_001",
                        "/workbench/bid/workflow?projectId=project_001");
        assertThat(AskActions.resolve(List.of(
                Map.of("type", "navigate", "target", "bid.matrix"),
                Map.of("type", "navigate", "target", "bid.workflow")),
                "SUPPLIER", "project_001"))
                .extracting(item -> item.get("target"))
                .containsExactly("bid.matrix");
    }

    @Test
    void projectScopedActionsRequireProjectId() {
        assertThat(AskActions.resolve(List.of(
                Map.of("type", "navigate", "target", "bid.documents.upload"),
                Map.of("type", "navigate", "target", "materials.enterprise")),
                "ADMIN", " "))
                .extracting(item -> item.get("target"))
                .containsExactly("materials.enterprise");
    }
}
