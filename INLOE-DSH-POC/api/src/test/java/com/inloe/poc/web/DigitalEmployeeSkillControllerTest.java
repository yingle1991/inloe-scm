package com.inloe.poc.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inloe.poc.auth.LogoutAuditHandler;
import com.inloe.poc.auth.PilotAuthProperties;
import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.auth.SecurityConfig;
import com.inloe.poc.gateway.AgentGatewayClient;
import com.inloe.poc.persistence.TaskPersistence;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = DigitalEmployeeSkillController.class)
@Import({SecurityConfig.class, GatewayExceptionHandler.class})
@EnableConfigurationProperties(PilotAuthProperties.class)
class DigitalEmployeeSkillControllerTest {

    private static final String BASE = "/api/digital-employees/sol-legal-contract-assistant/skills";

    @Autowired
    private MockMvc mvc;

    @MockBean
    private AgentGatewayClient gateway;

    @MockBean
    private TaskPersistence persistence;

    @MockBean
    private LogoutAuditHandler logoutAuditHandler;

    @Test
    void listsSkillsForLoggedInUser() throws Exception {
        when(gateway.listSolutionSkills("sol-legal-contract-assistant", "tenant_001"))
                .thenReturn(Map.of("skills", List.of(Map.of("skillId", "条款解释", "dshName", "clause-explanation"))));

        mvc.perform(get(BASE).with(user(principal("SUBMITTER"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.skills[0].dshName").value("clause-explanation"));
        verify(gateway).listSolutionSkills("sol-legal-contract-assistant", "tenant_001");
    }

    @Test
    void requiresAuthentication() throws Exception {
        mvc.perform(get(BASE)).andExpect(status().isUnauthorized());
    }

    @Test
    void nonAdminCannotCreateSkill() throws Exception {
        mvc.perform(post(BASE)
                        .with(user(principal("SUBMITTER")))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"dshName\":\"custom-check\",\"name\":\"自定义\",\"description\":\"说明\"}"))
                .andExpect(status().isForbidden());
        verify(gateway, never()).createSolutionSkill(anyString(), anyString(), anyString(), anyMap());
    }

    @Test
    void adminCreatesSkillWithAudit() throws Exception {
        when(gateway.createSolutionSkill(eq("sol-legal-contract-assistant"), eq("tenant_001"), eq("usr_admin"), anyMap()))
                .thenReturn(Map.of("skill", Map.of("skillId", "custom-check", "dshName", "custom-check")));

        mvc.perform(post(BASE)
                        .with(user(principal("ADMIN")))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"dshName\":\"custom-check\",\"name\":\"自定义\","
                                + "\"description\":\"说明\",\"instructions\":\"指令\",\"enabled\":true}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.skill.dshName").value("custom-check"));
        verify(gateway).createSolutionSkill(eq("sol-legal-contract-assistant"), eq("tenant_001"),
                eq("usr_admin"), anyMap());
        verify(persistence).recordAudit(eq("tenant_001"), eq("usr_admin"), eq("HUMAN"),
                eq("DIGITAL_EMPLOYEE_SKILL_CREATED"), eq("sol-legal-contract-assistant/custom-check"), any());
    }

    @Test
    void rejectsInvalidDshName() throws Exception {
        mvc.perform(post(BASE)
                        .with(user(principal("ADMIN")))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"dshName\":\"费用归类\",\"name\":\"名称\",\"description\":\"说明\"}"))
                .andExpect(status().isBadRequest());
        verify(gateway, never()).createSolutionSkill(anyString(), anyString(), anyString(), anyMap());
    }

    @Test
    void adminUpdatesResetsAndDeletesSkills() throws Exception {
        when(gateway.updateSolutionSkill(eq("sol-legal-contract-assistant"), eq("条款解释"),
                eq("tenant_001"), eq("usr_admin"), anyMap()))
                .thenReturn(Map.of("skill", Map.of("skillId", "条款解释", "enabled", false)));
        when(gateway.resetSolutionSkill("sol-legal-contract-assistant", "条款解释", "tenant_001", "usr_admin"))
                .thenReturn(Map.of("skills", List.of()));
        when(gateway.deleteSolutionSkill("sol-legal-contract-assistant", "custom-check", "tenant_001", "usr_admin"))
                .thenReturn(Map.of("deleted", true));

        mvc.perform(put(BASE + "/{skillId}", "条款解释")
                        .with(user(principal("ADMIN")))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.skill.enabled").value(false));
        mvc.perform(post(BASE + "/{skillId}/reset", "条款解释")
                        .with(user(principal("ADMIN")))
                        .with(csrf()))
                .andExpect(status().isOk());
        mvc.perform(delete(BASE + "/{skillId}", "custom-check")
                        .with(user(principal("ADMIN")))
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deleted").value(true));
        verify(gateway).updateSolutionSkill(eq("sol-legal-contract-assistant"), eq("条款解释"),
                eq("tenant_001"), eq("usr_admin"), anyMap());
        verify(gateway).resetSolutionSkill("sol-legal-contract-assistant", "条款解释", "tenant_001", "usr_admin");
        verify(gateway).deleteSolutionSkill("sol-legal-contract-assistant", "custom-check", "tenant_001", "usr_admin");
    }

    @Test
    void exportsVersionsAndUsageForLoggedInUser() throws Exception {
        when(gateway.exportSolutionSkills("sol-legal-contract-assistant", "tenant_001"))
                .thenReturn(Map.of("format", "inloe-skill-package", "version", "1.0", "skills", List.of()));
        when(gateway.listSolutionSkillVersions("sol-legal-contract-assistant", "tenant_001"))
                .thenReturn(Map.of("versions", List.of(Map.of("id", 1, "action", "update"))));
        when(gateway.solutionSkillUsage("sol-legal-contract-assistant", "tenant_001"))
                .thenReturn(Map.of("totalCalls", 2, "usage", List.of()));

        mvc.perform(get(BASE + "/export").with(user(principal("SUBMITTER"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.format").value("inloe-skill-package"));
        mvc.perform(get(BASE + "/versions").with(user(principal("SUBMITTER"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.versions[0].action").value("update"));
        mvc.perform(get(BASE + "/usage").with(user(principal("SUBMITTER"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalCalls").value(2));
    }

    @Test
    void adminImportsAndRestoresSkillVersionsWithAudit() throws Exception {
        when(gateway.importSolutionSkills(eq("sol-legal-contract-assistant"), eq("tenant_001"),
                eq("usr_admin"), anyMap()))
                .thenReturn(Map.of(
                        "dryRun", false,
                        "summary", Map.of("created", 1, "updated", 0, "unchanged", 1),
                        "version", Map.of("id", 3, "action", "import")));
        when(gateway.restoreSolutionSkillVersion("sol-legal-contract-assistant", 2L, "tenant_001", "usr_admin"))
                .thenReturn(Map.of("restoredFrom", 2, "version", Map.of("id", 4, "action", "restore")));

        mvc.perform(post(BASE + "/import")
                        .with(user(principal("ADMIN")))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"format\":\"inloe-skill-package\",\"version\":\"1.0\",\"skills\":[]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.summary.created").value(1));
        mvc.perform(post(BASE + "/versions/{versionId}/restore", 2)
                        .with(user(principal("ADMIN")))
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.restoredFrom").value(2));
        verify(persistence).recordAudit(eq("tenant_001"), eq("usr_admin"), eq("HUMAN"),
                eq("DIGITAL_EMPLOYEE_SKILL_IMPORTED"), eq("sol-legal-contract-assistant"), any());
        verify(persistence).recordAudit(eq("tenant_001"), eq("usr_admin"), eq("HUMAN"),
                eq("DIGITAL_EMPLOYEE_SKILL_VERSION_RESTORED"),
                eq("sol-legal-contract-assistant/version/2"), any());
    }

    @Test
    void nonAdminCannotImportSkills() throws Exception {
        mvc.perform(post(BASE + "/import")
                        .with(user(principal("SUBMITTER")))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"format\":\"inloe-skill-package\",\"version\":\"1.0\",\"skills\":[]}"))
                .andExpect(status().isForbidden());
        verify(gateway, never()).importSolutionSkills(anyString(), anyString(), anyString(), anyMap());
    }

    private static PilotUserPrincipal principal(String role) {
        return new PilotUserPrincipal("usr_" + role.toLowerCase(), "tester", "hash", "测试用户",
                "tenant_001", "project_001", role, true, (Instant) null);
    }
}
