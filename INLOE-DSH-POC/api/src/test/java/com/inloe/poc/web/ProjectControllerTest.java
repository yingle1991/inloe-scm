package com.inloe.poc.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inloe.poc.auth.LogoutAuditHandler;
import com.inloe.poc.auth.PilotAuthProperties;
import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.auth.SecurityConfig;
import com.inloe.poc.bid.BidBlockStore;
import com.inloe.poc.bid.BidDocumentRepository;
import com.inloe.poc.bid.BidDocumentView;
import com.inloe.poc.bid.BidProject;
import com.inloe.poc.bid.BidProjectRepository;
import com.inloe.poc.bid.BidProjectSummary;
import com.inloe.poc.bid.BidUploadService;
import com.inloe.poc.org.OrgScope;
import com.inloe.poc.org.OrgScopeService;
import com.inloe.poc.persistence.TaskPersistence;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = ProjectController.class)
@Import({SecurityConfig.class, GatewayExceptionHandler.class})
@EnableConfigurationProperties(PilotAuthProperties.class)
class ProjectControllerTest {

    @Autowired
    private MockMvc mvc;

    @MockBean
    private LogoutAuditHandler logoutAuditHandler;

    @MockBean
    private BidProjectRepository projects;

    @MockBean
    private OrgScopeService orgScope;

    @MockBean
    private BidUploadService uploads;

    @MockBean
    private BidDocumentRepository documents;

    @MockBean
    private BidBlockStore blocks;

    @MockBean
    private TaskPersistence persistence;

    @Test
    void adminListsAllProjectsFromTenant() throws Exception {
        when(orgScope.scopeFor(any())).thenReturn(OrgScope.allOf("tenant_001"));
        when(projects.listSummaries(eq("tenant_001"), isNull(), eq(200))).thenReturn(List.of(
                summary("project_001", "城市更新招标", "ZB-2026-001"),
                summary("project_002", "设备采购项目", "ZB-2026-002")));

        mvc.perform(get("/api/projects").with(user(principal("ADMIN", null))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].projectId").value("project_001"))
                .andExpect(jsonPath("$.items[0].name").value("城市更新招标"))
                .andExpect(jsonPath("$.items[0].documentCount").value(2));

        verify(projects).listSummaries("tenant_001", null, 200);
    }

    @Test
    void keywordFiltersByProjectFields() throws Exception {
        when(orgScope.scopeFor(any())).thenReturn(OrgScope.allOf("tenant_001"));
        when(projects.listSummaries(eq("tenant_001"), isNull(), eq(200))).thenReturn(List.of(
                summary("project_001", "城市更新招标", "ZB-2026-001"),
                summary("project_002", "设备采购项目", "ZB-2026-002")));

        mvc.perform(get("/api/projects").param("keyword", "设备").with(user(principal("ADMIN", null))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].projectId").value("project_002"));
    }

    @Test
    void nonAdminIsScopedToAuthorizedOrganizations() throws Exception {
        when(orgScope.scopeFor(any())).thenReturn(new OrgScope("tenant_001", false, Set.of("org_001")));
        when(projects.listSummaries(eq("tenant_001"), eq(Set.of("org_001")), eq(200)))
                .thenReturn(List.of(summary("project_001", "城市更新招标", "ZB-2026-001")));

        mvc.perform(get("/api/projects").with(user(principal("SUBMITTER", "org_001"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1));

        verify(projects).listSummaries("tenant_001", Set.of("org_001"), 200);
    }

    @Test
    void requiresAuthentication() throws Exception {
        mvc.perform(get("/api/projects")).andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsOverlongKeyword() throws Exception {
        mvc.perform(get("/api/projects").param("keyword", "x".repeat(65))
                        .with(user(principal("ADMIN", null))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void createsTendererProjectByDefault() throws Exception {
        when(orgScope.primaryOrgId(any())).thenReturn("org_001");
        when(projects.create("tenant_001", "org_001", "城市更新招标", "ZB-2026-001", "某单位",
                "tender", null, "TENDERER")).thenReturn(project("prj_new", "org_001", "TENDERER"));

        mvc.perform(post("/api/projects").with(user(principal("SUBMITTER", "org_001"))).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"城市更新招标\",\"code\":\"ZB-2026-001\",\"buyer\":\"某单位\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.projectId").value("prj_new"))
                .andExpect(jsonPath("$.bidderRole").value("TENDERER"));

        verify(persistence).recordAudit(eq("tenant_001"), eq("usr_test"), eq("HUMAN"),
                eq("BID_PROJECT_CREATE"), eq("prj_new"), any());
    }

    @Test
    void analystCannotCreateProject() throws Exception {
        mvc.perform(post("/api/projects").with(user(principal("ANALYST", "org_001"))).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"x\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void listsProjectDocumentsWithBlockCount() throws Exception {
        when(projects.find("tenant_001", "prj_1")).thenReturn(Optional.of(project("prj_1", "org_001", "TENDERER")));
        when(orgScope.canSeeData(any(), eq("org_001"))).thenReturn(true);
        when(documents.list("tenant_001", "prj_1", "tender", null, 100))
                .thenReturn(List.of(document("doc_1", "prj_1")));
        when(blocks.countByDocument("tenant_001", "prj_1", "doc_1")).thenReturn(12);

        mvc.perform(get("/api/projects/prj_1/documents").param("kind", "tender")
                        .with(user(principal("SUBMITTER", "org_001"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].documentId").value("doc_1"))
                .andExpect(jsonPath("$.items[0].blockCount").value(12));
    }

    @Test
    void uploadsProjectDocumentThroughSharedUploadService() throws Exception {
        when(projects.find("tenant_001", "prj_1")).thenReturn(Optional.of(project("prj_1", "org_001", "TENDERER")));
        when(orgScope.canSeeData(any(), eq("org_001"))).thenReturn(true);
        Map<String, Object> uploaded = new LinkedHashMap<>();
        uploaded.put("documentId", "doc_9");
        uploaded.put("filename", "tender.pdf");
        uploaded.put("sizeBytes", 3);
        uploaded.put("blockCount", 8);
        uploaded.put("pageCount", 2);
        when(uploads.upload(eq("tenant_001"), eq("prj_1"), eq("usr_test"), any(byte[].class),
                eq("tender.pdf"), eq("tender"), isNull(), isNull())).thenReturn(uploaded);
        when(documents.find("tenant_001", "prj_1", "doc_9"))
                .thenReturn(Optional.of(document("doc_9", "prj_1")));

        mvc.perform(multipart("/api/projects/prj_1/documents")
                        .file(new MockMultipartFile("file", "tender.pdf", "application/pdf", "pdf".getBytes()))
                        .with(user(principal("SUBMITTER", "org_001"))).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.documentId").value("doc_9"))
                .andExpect(jsonPath("$.blockCount").value(8))
                .andExpect(jsonPath("$.parseStatus").value("PARSED"));

        verify(persistence).recordAudit(eq("tenant_001"), eq("usr_test"), eq("HUMAN"),
                eq("BID_DOCUMENT_UPLOAD"), eq("doc_9"), any());
    }

    private static BidProjectSummary summary(String projectId, String name, String code) {
        BidProject project = new BidProject(projectId, "tenant_001", name, code, "某单位", "bidder",
                LocalDateTime.of(2026, 12, 31, 10, 0), "bidding", null,
                LocalDateTime.of(2026, 12, 1, 10, 0), "org_001");
        return new BidProjectSummary(project, 2, 12, 4);
    }

    private static BidProject project(String projectId, String orgId, String bidderRole) {
        return new BidProject(projectId, "tenant_001", "城市更新招标", "ZB-2026-001", "某单位",
                bidderRole, null, "tender", null, LocalDateTime.of(2026, 12, 31, 10, 0), orgId);
    }

    private static BidDocumentView document(String documentId, String projectId) {
        return new BidDocumentView(documentId, "tenant_001", projectId, "tender.pdf", "tender", null,
                "V1", "application/pdf", 1024L, "hash", "tenant_001/" + projectId + "/_incoming/" + documentId,
                "READY", "PARSED", 2, null, LocalDateTime.of(2026, 12, 31, 10, 0));
    }

    private static PilotUserPrincipal principal(String role, String orgId) {
        return new PilotUserPrincipal("usr_test", "tester", "hash", "测试用户",
                "tenant_001", "project_001", role, true, (Instant) null, orgId);
    }
}
