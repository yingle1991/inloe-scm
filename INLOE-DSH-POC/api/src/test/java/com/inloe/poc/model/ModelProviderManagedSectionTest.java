package com.inloe.poc.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class ModelProviderManagedSectionTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final SecretCipher cipher = SecretCipher.of("unit-test-secret");
    private final ModelProviderStore store = new ModelProviderStore(jdbc, new ObjectMapper(), cipher);

    @SuppressWarnings("unchecked")
    private void activeProviders(ModelProviderStore.Provider... providers) {
        when(jdbc.query(
                anyString(),
                org.mockito.ArgumentMatchers.<RowMapper<ModelProviderStore.Provider>>any(),
                eq((Object) "tenant_001"))).thenReturn(List.of(providers));
    }

    private ModelProviderStore.Provider provider(
            String id, String protocol, String baseUrl, String keyCipher, List<String> models) {
        return new ModelProviderStore.Provider(
                id, id + " 名称", protocol, baseUrl, keyCipher, models, models.get(0),
                true, false, true, "admin", "2026-12-22");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> findSetting(Map<String, Object> section, String ns) {
        return ((List<Map<String, Object>>) section.get("settings")).stream()
                .filter(item -> ns.equals(item.get("ns")))
                .findFirst()
                .orElseThrow();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> findCredential(Map<String, Object> section, String ref) {
        return ((List<Map<String, Object>>) section.get("credentials")).stream()
                .filter(item -> ref.equals(item.get("ref")))
                .findFirst()
                .orElseThrow();
    }

    @Test
    void derivesPiAiAndDeepseekSectionsFromActiveProviders() {
        activeProviders(
                provider("qwen-27b", ModelProviderStore.PROTOCOL_OPENAI, "https://llm.example/v1",
                        cipher.encrypt("sk-pi-secret"), List.of("qwen-27b", "qwen-max")),
                provider(ModelProviderStore.OFFICIAL_PROVIDER_ID, ModelProviderStore.PROTOCOL_DEEPSEEK,
                        "https://api.deepseek.com", cipher.encrypt("sk-ds-secret"), List.of("deepseek-chat")));

        Map<String, Object> section = store.managedSection("tenant_001");

        assertEquals(true, section.get("managed"));
        assertEquals("INLOE 管理端「模型配置」自动下发", section.get("label"));

        Map<String, Object> piSetting = findSetting(section, "llm-pi-ai");
        Map<String, Object> providers = (Map<String, Object>) ((Map<String, Object>) piSetting.get("patch")).get("providers");
        Map<String, Object> profile = (Map<String, Object>) providers.get("qwen-27b");
        assertEquals("qwen-27b 名称", profile.get("displayName"));
        assertEquals("openai-completions", profile.get("api"));
        assertEquals("https://llm.example/v1", profile.get("baseURL"));
        assertEquals("INLOE_PROVIDER_KEY_QWEN_27B", profile.get("apiKeyEnv"));
        List<Map<String, Object>> models = (List<Map<String, Object>>) profile.get("models");
        assertEquals(2, models.size());
        assertEquals("qwen-27b", models.get(0).get("id"));
        assertEquals("qwen-max", models.get(1).get("name"));

        Map<String, Object> dsSetting = findSetting(section, "llm-deepseek");
        assertEquals("DEEPSEEK_API_KEY", ((Map<String, Object>) dsSetting.get("patch")).get("apiKeyEnv"));

        assertEquals("sk-pi-secret",
                findCredential(section, "INLOE_PROVIDER_KEY_QWEN_27B").get("value"));
        assertEquals("sk-ds-secret",
                findCredential(section, ModelProviderStore.DEEPSEEK_KEY_REF).get("value"));
    }

    @Test
    void keepsRouteButOmitsCredentialWhenCipherCannotBeDecrypted() {
        activeProviders(provider("qwen-27b", ModelProviderStore.PROTOCOL_OPENAI, "https://llm.example/v1",
                "v1.invalid.invalid", List.of("qwen-27b")));

        Map<String, Object> section = store.managedSection("tenant_001");

        assertEquals(true, section.get("managed"));
        assertTrue(((List<?>) section.get("settings")).size() == 1);
        assertTrue(((List<?>) section.get("credentials")).isEmpty());
    }

    @Test
    void emptyActiveProvidersProducesUnmanagedEmptySection() {
        activeProviders();

        Map<String, Object> section = store.managedSection("tenant_001");

        assertEquals(false, section.get("managed"));
        assertTrue(((List<?>) section.get("settings")).isEmpty());
        assertTrue(((List<?>) section.get("credentials")).isEmpty());
        assertFalse(section.get("label") == null);
    }

    @Test
    void providerKeyRefNormalizesIdentifier() {
        assertEquals("INLOE_PROVIDER_KEY_QWEN_27B", ModelProviderStore.providerKeyRef("qwen-27b"));
        assertEquals("INLOE_PROVIDER_KEY_MY_MODEL", ModelProviderStore.providerKeyRef("My.Model"));
    }
}
