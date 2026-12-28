package com.inloe.poc.web;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inloe.poc.auth.PilotAuthProperties;
import com.inloe.poc.config.InternalApiProperties;
import com.inloe.poc.model.ModelProviderStore;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class InternalModelControllerTest {

    private static final String CALLER_SECRET = "internal-caller-secret";

    private final ModelProviderStore store = mock(ModelProviderStore.class);

    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new InternalModelController(
            store,
            new InternalApiProperties(CALLER_SECRET, 60),
            new PilotAuthProperties(5, 15, 8, null))).build();

    private final MockMvc unconfigured = MockMvcBuilders.standaloneSetup(new InternalModelController(
            store,
            new InternalApiProperties(null, 60),
            new PilotAuthProperties(5, 15, 8, null))).build();

    @Test
    void trustedCallerGetsDerivedModelSectionForDefaultTenant() throws Exception {
        Map<String, Object> section = new LinkedHashMap<>();
        section.put("managed", true);
        section.put("label", "INLOE 管理端「模型配置」自动下发");
        section.put("settings", java.util.List.of());
        when(store.managedSection("tenant_001")).thenReturn(section);

        mvc.perform(get("/internal/model-providers/managed")
                        .header(InternalModelController.CALLER_HEADER, CALLER_SECRET))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.app").value("inloe"))
                .andExpect(jsonPath("$.sections.model.managed").value(true))
                .andExpect(jsonPath("$.sections.model.label").value("INLOE 管理端「模型配置」自动下发"));

        verify(store).managedSection("tenant_001");
    }

    @Test
    void explicitTenantIsPassedToStore() throws Exception {
        when(store.managedSection("tenant_002")).thenReturn(new LinkedHashMap<>(Map.of("managed", false)));

        mvc.perform(get("/internal/model-providers/managed")
                        .param("app", "inloe")
                        .param("tenant", "tenant_002")
                        .header(InternalModelController.CALLER_HEADER, CALLER_SECRET))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sections.model.managed").value(false));

        verify(store).managedSection("tenant_002");
    }

    @Test
    void unknownAppReturnsEmptySectionsWithoutQueryingStore() throws Exception {
        mvc.perform(get("/internal/model-providers/managed")
                        .param("app", "other")
                        .header(InternalModelController.CALLER_HEADER, CALLER_SECRET))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.app").value("other"))
                .andExpect(jsonPath("$.sections").isEmpty());

        verifyNoInteractions(store);
    }

    @Test
    void missingCallerCredentialIsRejected() throws Exception {
        mvc.perform(get("/internal/model-providers/managed"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("INTERNAL_TOKEN_MISSING"));

        verifyNoInteractions(store);
    }

    @Test
    void wrongCallerCredentialIsRejected() throws Exception {
        mvc.perform(get("/internal/model-providers/managed")
                        .header(InternalModelController.CALLER_HEADER, "not-the-secret"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("INTERNAL_TOKEN_INVALID"));

        verifyNoInteractions(store);
    }

    @Test
    void unconfiguredCallerSecretReturns503() throws Exception {
        unconfigured.perform(get("/internal/model-providers/managed")
                        .header(InternalModelController.CALLER_HEADER, CALLER_SECRET))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error.code").value("AUTH_UNAVAILABLE"));

        verifyNoInteractions(store);
    }
}
