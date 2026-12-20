package com.inloe.poc.web;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inloe.poc.auth.LogoutAuditHandler;
import com.inloe.poc.auth.PilotAuthProperties;
import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.auth.SecurityConfig;
import com.inloe.poc.bid.supplier.SupplierMaterialService;
import com.inloe.poc.persistence.TaskPersistence;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = EnterpriseMaterialsController.class)
@Import(SecurityConfig.class)
@EnableConfigurationProperties(PilotAuthProperties.class)
class EnterpriseMaterialsControllerTest {

    @Autowired
    private MockMvc mvc;

    @MockBean
    private LogoutAuditHandler logoutAuditHandler;

    @MockBean
    private SupplierMaterialService materials;

    @MockBean
    private TaskPersistence persistence;

    @Test
    void adminPageAutoBindsAccountOrganizationAndHasNoSubjectOrProjectControls() throws Exception {
        when(materials.view(eq("tenant_001"), eq("org_root"), any(LocalDate.class)))
                .thenReturn(materialsView("集团总部"));

        mvc.perform(get("/workbench/materials")
                        .param("subject", "冒用其他企业")
                        .param("projectId", "project_999")
                        .with(user(principal("ADMIN", "project_001", "org_root", "集团总部", null))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("企业资料维护")))
                .andExpect(content().string(containsString("当前所属企业")))
                .andExpect(content().string(containsString("集团总部")))
                .andExpect(content().string(containsString("href=\"/workbench/materials\"")))
                .andExpect(content().string(containsString("action=\"/workbench/materials/upload\"")))
                .andExpect(content().string(containsString("action=\"/workbench/materials/qualifications\"")))
                .andExpect(content().string(containsString("/workbench/materials/smat_1/kb")))
                .andExpect(content().string(containsString("name=\"_csrf\"")))
                .andExpect(content().string(not(containsString("name=\"subject\""))))
                .andExpect(content().string(not(containsString("name=\"projectId\""))))
                .andExpect(content().string(not(containsString("切换主体"))))
                .andExpect(content().string(not(containsString("投标人主体"))))
                .andExpect(content().string(not(containsString("选择或输入投标人全称"))))
                .andExpect(content().string(not(containsString("冒用其他企业"))))
                .andExpect(content().string(not(containsString("/workbench/bid/materials"))))
                .andExpect(content().string(containsString("&lt;script&gt;alert(1)&lt;/script&gt;")))
                .andExpect(content().string(not(containsString("<script>alert(1)"))));

        verify(materials).view(eq("tenant_001"), eq("org_root"), any(LocalDate.class));
    }

    @Test
    void supplierWithoutExplicitBindingFallsBackToAccountOrganization() throws Exception {
        when(materials.view(eq("tenant_001"), eq("org_root"), any(LocalDate.class)))
                .thenReturn(materialsView("集团总部"));

        mvc.perform(get("/workbench/materials")
                        .param("subject", "冒用其他企业")
                        .with(user(principal("SUPPLIER", "project_001", "org_root", "集团总部", null))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("集团总部")))
                .andExpect(content().string(containsString("action=\"/workbench/materials/upload\"")))
                .andExpect(content().string(not(containsString("投标人主体"))))
                .andExpect(content().string(not(containsString("切换主体"))))
                .andExpect(content().string(not(containsString("冒用其他企业"))));

        verify(materials).view(eq("tenant_001"), eq("org_root"), any(LocalDate.class));
    }

    @Test
    void supplierWithBoundEnterpriseUsesBoundSubjectAndEscapesContent() throws Exception {
        when(materials.view(eq("tenant_001"), eq("北京示例科技有限公司"), any(LocalDate.class)))
                .thenReturn(materialsView("北京示例科技有限公司"));

        mvc.perform(get("/workbench/materials")
                        .with(user(principal("SUPPLIER", "project_001", "org_root", "集团总部",
                                "北京示例科技有限公司"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("当前所属企业")))
                .andExpect(content().string(containsString("北京示例科技有限公司")))
                .andExpect(content().string(containsString("登记映射")))
                .andExpect(content().string(containsString("&lt;script&gt;alert(1)&lt;/script&gt;")))
                .andExpect(content().string(not(containsString("<script>"))))
                .andExpect(content().string(not(containsString("<img src=x"))))
                .andExpect(content().string(containsString("&lt;img src=x onerror=alert(1)&gt;")));

        verify(materials).view(eq("tenant_001"), eq("北京示例科技有限公司"), any(LocalDate.class));
    }

    @Test
    void accountWithoutEnterpriseGets403WithClearMessage() throws Exception {
        mvc.perform(get("/workbench/materials")
                        .with(user(principal("ADMIN", "project_001", null, null, null))))
                .andExpect(status().isForbidden())
                .andExpect(content().string(containsString("当前账号未归属企业，请联系管理员配置所属组织")));
        verify(materials, never()).view(any(), any(), any());
    }

    @Test
    void internalRolesGet403OnPageAndCannotMutate() throws Exception {
        for (String role : List.of("SUBMITTER", "APPROVER", "ANALYST")) {
            mvc.perform(get("/workbench/materials")
                            .with(user(principal(role, "project_001", "org_root", "集团总部", null))))
                    .andExpect(status().isForbidden())
                    .andExpect(content().string(containsString("企业资料维护仅对供应商与管理员开放")))
                    .andExpect(content().string(not(containsString("href=\"/workbench/materials\""))));
        }
        verify(materials, never()).view(any(), any(), any());

        MockMultipartFile file = new MockMultipartFile("file", "license.txt", "text/plain",
                "统一社会信用代码".getBytes());
        mvc.perform(multipart("/workbench/materials/upload").file(file)
                        .with(user(principal("APPROVER", "project_001", "org_root", "集团总部", null)))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/workbench/materials"))
                .andExpect(flash().attribute("error", containsString("仅供应商与管理员可维护企业资料")));
        mvc.perform(post("/workbench/materials/qualifications")
                        .param("name", "证书")
                        .with(user(principal("SUBMITTER", "project_001", "org_root", "集团总部", null)))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/workbench/materials"))
                .andExpect(flash().attribute("error", containsString("仅供应商与管理员可维护企业资料")));
        verify(materials, never()).upload(any(), any(), any(), any(), any(), any(), any(), any());
        verify(materials, never()).saveQualification(any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void uploadUsesAccountEnterpriseIgnoringForgedSubjectAndProjectAndAudits() throws Exception {
        when(materials.upload(eq("tenant_001"), eq("org_root"), eq("qualification"),
                eq("营业执照"), any(byte[].class), eq("license.txt"), eq("user_001"), eq("测试SUPPLIER")))
                .thenReturn(Map.of("materialId", "smat_1", "title", "营业执照", "filename", "license.txt",
                        "materialType", "qualification", "parseStatus", "PARSED", "chunkCount", 2));
        MockMultipartFile file = new MockMultipartFile("file", "license.txt", "text/plain",
                "统一社会信用代码".getBytes());

        mvc.perform(multipart("/workbench/materials/upload").file(file)
                        .param("materialType", "qualification")
                        .param("title", "营业执照")
                        .param("subject", "冒用其他企业")
                        .param("projectId", "project_999")
                        .with(user(principal("SUPPLIER", "project_001", "org_root", "集团总部", null)))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/workbench/materials"))
                .andExpect(flash().attribute("notice", containsString("已上传内部资料")));

        verify(materials).upload(eq("tenant_001"), eq("org_root"), eq("qualification"),
                eq("营业执照"), any(byte[].class), eq("license.txt"), eq("user_001"), eq("测试SUPPLIER"));
        verify(persistence).recordAudit(eq("tenant_001"), eq("user_001"), eq("HUMAN"),
                eq("ENTERPRISE_MATERIAL_UPLOAD"), eq("smat_1"), any());
    }

    @Test
    void kbMappingAndQualificationMutationsUseAccountEnterpriseAndAudit() throws Exception {
        when(materials.registerKbMapping("tenant_001", "北京示例科技有限公司", "smat_1",
                "doc_001", "kb_001", "proj_qf"))
                .thenReturn(new com.inloe.poc.bid.supplier.SupplierMaterialStore.Material("smat_1",
                        "tenant_001", "北京示例科技有限公司", "qualification", "营业执照", "license.txt",
                        "text/plain", 12L, "sha", "key", "PARSED", null, "text", 1, 1,
                        "doc_001", "kb_001", "proj_qf", "REGISTERED", "user_001", "测试SUPPLIER",
                        "2026-12-20 10:00:00", "2026-12-20 10:00:00"));

        mvc.perform(post("/workbench/materials/smat_1/kb")
                        .param("kbDocumentId", "doc_001")
                        .param("kbKnowledgebaseId", "kb_001")
                        .param("kbProjectId", "proj_qf")
                        .param("subject", "冒用其他企业")
                        .param("projectId", "project_999")
                        .with(user(principal("SUPPLIER", "project_001", "org_root", "集团总部",
                                "北京示例科技有限公司")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/workbench/materials"))
                .andExpect(flash().attribute("notice", containsString("doc_001")));
        verify(persistence).recordAudit(eq("tenant_001"), eq("user_001"), eq("HUMAN"),
                eq("ENTERPRISE_MATERIAL_KB_MAP"), eq("smat_1"), any());

        when(materials.saveQualification(eq("tenant_001"), eq("北京示例科技有限公司"), eq(null),
                eq("qualification"), eq("建筑业企业资质"), eq("D123"), eq("住建委"), eq("一级"),
                eq(LocalDate.of(2026, 1, 1)), eq(LocalDate.of(2027, 12, 31)), eq("active"),
                eq("smat_1"), eq(null), eq(null), eq("user_001")))
                .thenReturn(new com.inloe.poc.bid.supplier.SupplierMaterialStore.Qualification("sql_1",
                        "tenant_001", "北京示例科技有限公司", "qualification", "建筑业企业资质",
                        "D123", "住建委", "一级", LocalDate.of(2026, 1, 1), LocalDate.of(2027, 12, 31),
                        "active", "smat_1", null, null, "user_001", "2026-12-20 10:00:00",
                        "user_001", "2026-12-20 10:00:00", "2026-12-20 10:00:00"));
        when(materials.deleteQualification("tenant_001", "北京示例科技有限公司", "sql_1")).thenReturn(true);

        mvc.perform(post("/workbench/materials/qualifications")
                        .param("materialType", "qualification")
                        .param("name", "建筑业企业资质")
                        .param("certNo", "D123")
                        .param("issuer", "住建委")
                        .param("levelOrScope", "一级")
                        .param("validFrom", "2026-01-01")
                        .param("validTo", "2027-12-31")
                        .param("status", "active")
                        .param("sourceMaterialId", "smat_1")
                        .param("subject", "冒用其他企业")
                        .param("projectId", "project_999")
                        .with(user(principal("SUPPLIER", "project_001", "org_root", "集团总部",
                                "北京示例科技有限公司")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/workbench/materials"))
                .andExpect(flash().attribute("notice", containsString("已新增资质")));
        verify(persistence).recordAudit(eq("tenant_001"), eq("user_001"), eq("HUMAN"),
                eq("ENTERPRISE_QUALIFICATION_SAVE"), eq("sql_1"), any());

        mvc.perform(post("/workbench/materials/qualifications/sql_1/delete")
                        .param("subject", "冒用其他企业")
                        .param("projectId", "project_999")
                        .with(user(principal("SUPPLIER", "project_001", "org_root", "集团总部",
                                "北京示例科技有限公司")))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/workbench/materials"))
                .andExpect(flash().attribute("notice", containsString("已删除资质")));
        verify(materials).deleteQualification("tenant_001", "北京示例科技有限公司", "sql_1");
        verify(persistence).recordAudit(eq("tenant_001"), eq("user_001"), eq("HUMAN"),
                eq("ENTERPRISE_QUALIFICATION_DELETE"), eq("sql_1"), any());
    }

    private static PilotUserPrincipal principal(String role, String projectId, String orgId,
            String orgName, String supplierSubject) {
        return new PilotUserPrincipal("user_001", role.toLowerCase() + "_user", "hash", "测试" + role,
                "tenant_001", projectId, role, true, null, orgId, orgName, supplierSubject);
    }

    private static Map<String, Object> materialsView(String enterprise) {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("materialsTotal", 1);
        summary.put("parsed", 1);
        summary.put("parseFailed", 0);
        summary.put("kbMapped", 1);
        summary.put("qualificationsTotal", 2);
        summary.put("qualificationsActive", 1);
        summary.put("qualificationsInvalid", 1);
        summary.put("qualificationsExpiring", 0);
        Map<String, Object> material = new LinkedHashMap<>();
        material.put("materialId", "smat_1");
        material.put("materialType", "qualification");
        material.put("materialTypeLabel", "资质证书");
        material.put("title", "营业执照 <img src=x onerror=alert(1)>");
        material.put("filename", "license.txt");
        material.put("sizeBytes", 128L);
        material.put("parseStatus", "PARSED");
        material.put("parseStatusLabel", "已解析");
        material.put("parseError", "");
        material.put("pageCount", 1);
        material.put("chunkCount", 2);
        material.put("kbDocumentId", "doc_001");
        material.put("kbKnowledgebaseId", "kb_001");
        material.put("kbProjectId", "proj_qf");
        material.put("kbSyncStatus", "REGISTERED");
        material.put("kbStatusLabel", "已登记千帆映射");
        material.put("kbMapped", true);
        material.put("createdByName", "测试SUPPLIER");
        material.put("createdAt", "2026-12-20 10:00:00");
        material.put("preview", "统一社会信用代码 91110000");
        Map<String, Object> qValid = new LinkedHashMap<>();
        qValid.put("qualificationId", "sql_1");
        qValid.put("materialType", "qualification");
        qValid.put("materialTypeLabel", "资质证书");
        qValid.put("name", "<script>alert(1)</script>");
        qValid.put("certNo", "D123");
        qValid.put("issuer", "住建委");
        qValid.put("levelOrScope", "一级");
        qValid.put("validFrom", "2026-01-01");
        qValid.put("validTo", "2027-12-31");
        qValid.put("status", "active");
        qValid.put("statusLabel", "有效");
        qValid.put("effectiveStatus", "active");
        qValid.put("effectiveStatusLabel", "有效");
        qValid.put("validityLabel", "有效");
        qValid.put("effective", true);
        qValid.put("sourceMaterialId", "smat_1");
        qValid.put("assetId", "");
        qValid.put("fieldsJson", "");
        qValid.put("verifiedBy", "");
        qValid.put("verifiedAt", "");
        qValid.put("createdAt", "2026-12-20 10:00:00");
        qValid.put("updatedAt", "2026-12-20 10:00:00");
        Map<String, Object> qInvalid = new LinkedHashMap<>(qValid);
        qInvalid.put("qualificationId", "sql_2");
        qInvalid.put("name", "过期资质");
        qInvalid.put("statusLabel", "已过期");
        qInvalid.put("effectiveStatus", "expired");
        qInvalid.put("effectiveStatusLabel", "已过期");
        qInvalid.put("validityLabel", "已过期");
        qInvalid.put("effective", false);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("subject", enterprise);
        view.put("materials", List.of(material));
        view.put("qualifications", List.of(qValid, qInvalid));
        view.put("summary", summary);
        return view;
    }
}
