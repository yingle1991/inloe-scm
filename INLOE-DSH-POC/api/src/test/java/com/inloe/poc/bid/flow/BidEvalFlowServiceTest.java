package com.inloe.poc.bid.flow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.bid.BidDocumentRepository;
import com.inloe.poc.bid.BidProjectRepository;
import com.inloe.poc.bid.flow.BidEvalFlowDtos.SaveTemplateRequest;
import com.inloe.poc.bid.flow.BidEvalFlowDtos.StepInput;
import com.inloe.poc.org.OrgScopeService;
import com.inloe.poc.persistence.TaskPersistence;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.access.AccessDeniedException;

class BidEvalFlowServiceTest {

    private BidEvalFlowStore store;
    private TaskPersistence persistence;
    private BidEvalFlowService service;

    @BeforeEach
    void setUp() {
        store = mock(BidEvalFlowStore.class);
        persistence = mock(TaskPersistence.class);
        service = new BidEvalFlowService(
                store,
                mock(BidEvalFlowEngine.class),
                mock(BidProjectRepository.class),
                mock(BidDocumentRepository.class),
                mock(OrgScopeService.class),
                persistence,
                new BidEvalFlowProperties(0, 0, 0, 0, 0, null, 0));
    }

    @Test
    void submitterCannotSaveFlowTemplate() {
        SaveTemplateRequest request = new SaveTemplateRequest(null, "精简模板", null, 8,
                List.of(new StepInput("bbmg-bid-evidence-verify", false, 60)));

        assertThrows(AccessDeniedException.class,
                () -> service.saveTemplate(principal("SUBMITTER"), request));

        verify(store, never()).upsertTemplate(any());
        verify(persistence, never()).recordAudit(any(), any(), any(), any(), any(), any());
    }

    @Test
    void adminSavesCustomTemplateWithValidatedStepsAndAudit() {
        when(store.listTemplates("tenant_001")).thenReturn(List.of());
        when(store.findTemplate(any(), any())).thenReturn(Optional.empty());

        Map<String, Object> saved = service.saveTemplate(principal("ADMIN"),
                new SaveTemplateRequest(null, "精简模板", "停用引文核验", 8,
                        List.of(new StepInput("bbmg-bid-evidence-verify", false, 60),
                                new StepInput("bbmg-bid-page-ocr", true, 120))));

        String templateId = String.valueOf(saved.get("templateId"));
        assertTrue(templateId.matches("tpl_[0-9a-f]{22}"), templateId);
        assertEquals("精简模板", saved.get("name"));
        assertEquals(false, saved.get("builtIn"));
        assertEquals(8, saved.get("maxItems"));
        assertEquals(true, ((Map<?, ?>) saved.get("humanGate")).get("locked"));

        ArgumentCaptor<BidEvalFlowTemplate> captor = ArgumentCaptor.forClass(BidEvalFlowTemplate.class);
        verify(store).upsertTemplate(captor.capture());
        BidEvalFlowTemplate tpl = captor.getValue();
        assertEquals("tenant_001", tpl.tenantId());
        assertEquals(8, tpl.config().get("maxItems"));
        Map<?, ?> steps = (Map<?, ?>) tpl.config().get("steps");
        assertEquals(9, steps.size());
        Map<?, ?> evidence = (Map<?, ?>) steps.get("bbmg-bid-evidence-verify");
        assertEquals(false, evidence.get("enabled"));
        assertEquals(60, evidence.get("timeoutSeconds"));
        Map<?, ?> ocr = (Map<?, ?>) steps.get("bbmg-bid-page-ocr");
        assertEquals(true, ocr.get("enabled"));
        assertEquals(120, ocr.get("timeoutSeconds"));
        Map<?, ?> scoreItem = (Map<?, ?>) steps.get("bbmg-bid-score-item");
        assertEquals(true, scoreItem.get("enabled"));
        assertEquals(300, scoreItem.get("timeoutSeconds"));

        verify(persistence).recordAudit(eq("tenant_001"), eq("usr_admin"), eq("USER"),
                eq("BID_EVAL_FLOW_TEMPLATE_SAVED"), eq(templateId), any());
    }

    @Test
    void defaultTemplateIsVirtualAndCannotBeModified() {
        Map<String, Object> list = service.listTemplates(principal("ADMIN"));
        List<?> templates = (List<?>) list.get("templates");
        assertEquals(1, templates.size());
        Map<?, ?> defaultTpl = (Map<?, ?>) templates.get(0);
        assertEquals("default", defaultTpl.get("templateId"));
        assertEquals(true, defaultTpl.get("builtIn"));
        assertEquals(10, defaultTpl.get("maxItems"));
        assertEquals(9, ((List<?>) defaultTpl.get("steps")).size());

        BidEvalFlowException error = assertThrows(BidEvalFlowException.class,
                () -> service.saveTemplate(principal("ADMIN"),
                        new SaveTemplateRequest("default", "改名", null, 8, List.of())));
        assertEquals("FLOW_TEMPLATE_INVALID", error.code());
        verify(store, never()).upsertTemplate(any());
    }

    @Test
    void templateValidationRejectsUnknownDuplicatesRequiredAndRanges() {
        BidEvalFlowException unknown = assertThrows(BidEvalFlowException.class,
                () -> service.saveTemplate(principal("ADMIN"), new SaveTemplateRequest(null, "模板", null, 8,
                        List.of(new StepInput("bbmg-bid-unknown", true, 60)))));
        assertEquals("FLOW_TEMPLATE_INVALID", unknown.code());

        BidEvalFlowException duplicate = assertThrows(BidEvalFlowException.class,
                () -> service.saveTemplate(principal("ADMIN"), new SaveTemplateRequest(null, "模板", null, 8,
                        List.of(new StepInput("bbmg-bid-evidence-verify", true, 60),
                                new StepInput("bbmg-bid-evidence-verify", false, 60)))));
        assertEquals("FLOW_TEMPLATE_INVALID", duplicate.code());

        BidEvalFlowException required = assertThrows(BidEvalFlowException.class,
                () -> service.saveTemplate(principal("ADMIN"), new SaveTemplateRequest(null, "模板", null, 8,
                        List.of(new StepInput("bbmg-bid-score-item", false, 60)))));
        assertEquals("FLOW_REQUIRED_STEP", required.code());

        BidEvalFlowException timeout = assertThrows(BidEvalFlowException.class,
                () -> service.saveTemplate(principal("ADMIN"), new SaveTemplateRequest(null, "模板", null, 8,
                        List.of(new StepInput("bbmg-bid-evidence-verify", true, 4)))));
        assertEquals("FLOW_TEMPLATE_INVALID", timeout.code());

        BidEvalFlowException maxItems = assertThrows(BidEvalFlowException.class,
                () -> service.saveTemplate(principal("ADMIN"), new SaveTemplateRequest(null, "模板", null, 31,
                        List.of())));
        assertEquals("FLOW_TEMPLATE_INVALID", maxItems.code());

        verify(store, never()).upsertTemplate(any());
    }

    @Test
    void getTemplateLoadsCustomAndRejectsMissing() {
        BidEvalFlowTemplate custom = new BidEvalFlowTemplate("tpl_0123456789abcdefghijkl", "tenant_001",
                "自定义模板", "说明", Map.of("maxItems", 6, "steps", Map.of(
                        "bbmg-bid-evidence-verify", Map.of("enabled", false, "timeoutSeconds", 90))),
                "usr_admin", "管理员", "usr_admin", "管理员", null, null);
        when(store.findTemplate("tenant_001", "tpl_0123456789abcdefghijkl"))
                .thenReturn(Optional.of(custom));
        when(store.findTemplate("tenant_001", "tpl_missing")).thenReturn(Optional.empty());

        Map<String, Object> view = service.getTemplate(principal("SUBMITTER"), "tpl_0123456789abcdefghijkl");
        assertEquals("tpl_0123456789abcdefghijkl", view.get("templateId"));
        assertEquals(6, view.get("maxItems"));
        assertFalse((Boolean) view.get("builtIn"));
        List<?> steps = (List<?>) view.get("steps");
        Map<?, ?> evidence = steps.stream().map(s -> (Map<?, ?>) s)
                .filter(s -> "bbmg-bid-evidence-verify".equals(s.get("agentProfile")))
                .findFirst().orElse(null);
        assertNotNull(evidence);
        assertEquals(false, evidence.get("enabled"));
        assertEquals(90, evidence.get("timeoutSeconds"));

        BidEvalFlowException missing = assertThrows(BidEvalFlowException.class,
                () -> service.getTemplate(principal("SUBMITTER"), "tpl_missing"));
        assertEquals("FLOW_TEMPLATE_NOT_FOUND", missing.code());
    }

    private static PilotUserPrincipal principal(String role) {
        return new PilotUserPrincipal("usr_" + role.toLowerCase(), role.toLowerCase(), "hash",
                "测试" + role, "tenant_001", null, role, true, (Instant) null);
    }
}
