package com.inloe.poc.model;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** 模型服务商配置存储：API Key 只存密文，读出时才解密。 */
@Repository
public class ModelProviderStore {

    public static final String PROTOCOL_OPENAI = "openai-completions";
    public static final String PROTOCOL_DEEPSEEK = "deepseek-official";
    public static final String OFFICIAL_PROVIDER_ID = "deepseek-official";
    public static final String DEEPSEEK_KEY_REF = "DEEPSEEK_API_KEY";

    private static final Set<String> PROTOCOLS = Set.of(PROTOCOL_OPENAI, PROTOCOL_DEEPSEEK);

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final SecretCipher cipher;

    public ModelProviderStore(JdbcTemplate jdbc, ObjectMapper json, SecretCipher cipher) {
        this.jdbc = jdbc;
        this.json = json;
        this.cipher = cipher;
    }

    public record Provider(
            String providerId,
            String displayName,
            String apiProtocol,
            String baseUrl,
            String apiKeyCipher,
            List<String> models,
            String defaultModel,
            boolean isDefault,
            boolean isFallback,
            boolean enabled,
            String updatedBy,
            String updatedAt) {
    }

    public List<Map<String, Object>> list(String tenantId) {
        List<Provider> rows = jdbc.query(
                "SELECT * FROM inloe_model_provider WHERE tenant_id = ?"
                        + " ORDER BY is_default DESC, updated_at DESC, provider_id",
                (rs, i) -> map(rs), tenantId);
        List<Map<String, Object>> views = new ArrayList<>(rows.size());
        for (Provider row : rows) {
            views.add(view(row));
        }
        return views;
    }

    /**
     * Inloe 插件受管模型段：由启用中的模型服务商自动派生为 DSH 设置补丁与凭据引用，
     * 经 zc-mcp-gateway 下发给插件，不再单独维护第二份模型配置。
     */
    public Map<String, Object> managedSection(String tenantId) {
        List<Map<String, Object>> settings = new ArrayList<>();
        List<Map<String, Object>> credentials = new ArrayList<>();
        Map<String, Object> piProviders = new LinkedHashMap<>();
        boolean deepseekOfficial = false;
        List<Provider> active = jdbc.query(
                "SELECT * FROM inloe_model_provider WHERE tenant_id = ? AND enabled = 1"
                        + " ORDER BY is_default DESC, provider_id",
                (rs, i) -> map(rs), tenantId);
        for (Provider provider : active) {
            String plainKey = null;
            try {
                plainKey = decryptKey(provider);
            } catch (RuntimeException e) {
                // 密钥轮换/密文损坏导致无法解密：仍下发路由但省略凭据，等待管理员重新保存 Key
            }
            if (PROTOCOL_DEEPSEEK.equals(provider.apiProtocol())) {
                deepseekOfficial = true;
                if (plainKey != null && !plainKey.isBlank()) {
                    credentials.add(credentialEntry(DEEPSEEK_KEY_REF, plainKey));
                }
                continue;
            }
            String keyRef = providerKeyRef(provider.providerId());
            Map<String, Object> profile = new LinkedHashMap<>();
            profile.put("displayName", provider.displayName());
            profile.put("api", PROTOCOL_OPENAI);
            profile.put("baseURL", provider.baseUrl());
            List<Map<String, Object>> models = new ArrayList<>();
            for (String model : provider.models()) {
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("id", model);
                entry.put("name", model);
                models.add(entry);
            }
            profile.put("models", models);
            profile.put("apiKeyEnv", keyRef);
            piProviders.put(provider.providerId(), profile);
            if (plainKey != null && !plainKey.isBlank()) {
                credentials.add(credentialEntry(keyRef, plainKey));
            }
        }
        if (!piProviders.isEmpty()) {
            Map<String, Object> patch = new LinkedHashMap<>();
            patch.put("providers", piProviders);
            settings.add(settingEntry("llm-pi-ai", patch));
        }
        if (deepseekOfficial) {
            Map<String, Object> patch = new LinkedHashMap<>();
            patch.put("apiKeyEnv", DEEPSEEK_KEY_REF);
            settings.add(settingEntry("llm-deepseek", patch));
        }
        Map<String, Object> section = new LinkedHashMap<>();
        section.put("managed", !settings.isEmpty());
        section.put("label", "INLOE 管理端「模型配置」自动下发");
        section.put("settings", settings);
        section.put("credentials", credentials);
        section.put("hidden_sections", List.of());
        return section;
    }

    /** DSH 凭据引用名：大写字母/数字/下划线，供客户端 credentials.set 使用。 */
    public static String providerKeyRef(String providerId) {
        return "INLOE_PROVIDER_KEY_"
                + providerId.toUpperCase(java.util.Locale.ROOT).replaceAll("[^A-Z0-9]", "_");
    }

    private static Map<String, Object> settingEntry(String ns, Map<String, Object> patch) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("ns", ns);
        entry.put("patch", patch);
        return entry;
    }

    private static Map<String, Object> credentialEntry(String ref, String value) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("ref", ref);
        entry.put("value", value);
        return entry;
    }

    public Optional<Provider> find(String tenantId, String providerId) {
        List<Provider> rows = jdbc.query(
                "SELECT * FROM inloe_model_provider WHERE tenant_id = ? AND provider_id = ?",
                (rs, i) -> map(rs), tenantId, providerId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    /** 前端任务级下拉：只返回启用中的服务商，供默认选择。 */
    public Optional<Provider> activeDefault(String tenantId) {
        List<Provider> rows = jdbc.query(
                "SELECT * FROM inloe_model_provider WHERE tenant_id = ? AND is_default = 1 AND enabled = 1",
                (rs, i) -> map(rs), tenantId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Transactional
    public Map<String, Object> save(String tenantId, String actor, ModelProviderDtos.SaveRequest request) {
        String providerId = validateProviderId(request.providerId());
        String displayName = requireText(request.displayName(), "显示名称");
        String protocol = normalizeProtocol(request.apiProtocol());
        String baseUrl = trimToNull(request.baseUrl());
        if (PROTOCOL_OPENAI.equals(protocol)) {
            baseUrl = requireBaseUrl(baseUrl);
        } else if (protocol.equals(PROTOCOL_DEEPSEEK) && !OFFICIAL_PROVIDER_ID.equals(providerId)) {
            throw ModelProviderException.badRequest("官方直连协议的服务商标识必须是 " + OFFICIAL_PROVIDER_ID);
        }
        String defaultModel = requireText(request.defaultModel(), "默认模型");
        List<String> models = normalizeModels(request.models(), defaultModel);
        if (!models.contains(defaultModel)) {
            models.add(0, defaultModel);
        }

        Optional<Provider> existing = find(tenantId, providerId);
        String sealed;
        if (Boolean.TRUE.equals(request.clearApiKey())) {
            sealed = null;
        } else if (request.apiKey() != null && !request.apiKey().isBlank()) {
            sealed = cipher.encrypt(request.apiKey().trim());
        } else {
            sealed = existing.map(Provider::apiKeyCipher).orElse(null);
        }

        boolean enabled = request.enabled() == null
                ? existing.map(Provider::enabled).orElse(true)
                : request.enabled();

        if (existing.isPresent()) {
            boolean wasDefault = existing.get().isDefault();
            boolean keepDefault = wasDefault && enabled;
            boolean keepFallback = existing.get().isFallback() && enabled;
            jdbc.update("UPDATE inloe_model_provider SET display_name = ?, api_protocol = ?, base_url = ?,"
                            + " api_key_cipher = ?, models_json = ?, default_model = ?, enabled = ?,"
                            + " is_default = ?, is_fallback = ?, updated_by = ?, updated_at = CURRENT_TIMESTAMP(3)"
                            + " WHERE tenant_id = ? AND provider_id = ?",
                    displayName, protocol, baseUrl, sealed, writeJson(models), defaultModel,
                    enabled, keepDefault, keepFallback, actor, tenantId, providerId);
        } else {
            boolean defaultExists = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM inloe_model_provider WHERE tenant_id = ? AND is_default = 1",
                    Long.class, tenantId) > 0;
            boolean isDefault = enabled && !defaultExists;
            try {
                jdbc.update("INSERT INTO inloe_model_provider (tenant_id, provider_id, display_name,"
                                + " api_protocol, base_url, api_key_cipher, models_json, default_model,"
                                + " is_default, is_fallback, enabled, created_by, updated_by)"
                                + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?, ?)",
                        tenantId, providerId, displayName, protocol, baseUrl, sealed,
                        writeJson(models), defaultModel, isDefault, enabled, actor, actor);
            } catch (DuplicateKeyException e) {
                throw ModelProviderException.conflict("模型服务商 " + providerId + " 已存在，请刷新后重试");
            }
        }
        if (!enabled) {
            jdbc.update("UPDATE inloe_model_provider SET is_default = 0, is_fallback = 0"
                    + " WHERE tenant_id = ? AND provider_id = ?", tenantId, providerId);
        } else {
            Long activeDefaults = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM inloe_model_provider"
                            + " WHERE tenant_id = ? AND is_default = 1 AND enabled = 1",
                    Long.class, tenantId);
            if (activeDefaults == null || activeDefaults == 0) {
                jdbc.update("UPDATE inloe_model_provider SET is_default = 1"
                        + " WHERE tenant_id = ? AND provider_id = ?", tenantId, providerId);
            }
        }
        return view(find(tenantId, providerId).orElseThrow(
                () -> ModelProviderException.notFound(providerId)));
    }

    @Transactional
    public Map<String, Object> setDefault(String tenantId, String providerId) {
        Provider target = find(tenantId, providerId).orElseThrow(
                () -> ModelProviderException.notFound(providerId));
        if (!target.enabled()) {
            throw ModelProviderException.conflict("服务商已停用，启用后才能设为默认");
        }
        jdbc.update("UPDATE inloe_model_provider SET is_default = 0 WHERE tenant_id = ?", tenantId);
        jdbc.update("UPDATE inloe_model_provider SET is_default = 1 WHERE tenant_id = ? AND provider_id = ?",
                tenantId, providerId);
        return view(find(tenantId, providerId).orElseThrow(
                () -> ModelProviderException.notFound(providerId)));
    }

    @Transactional
    public Map<String, Object> setFallback(String tenantId, String providerId) {
        Provider target = find(tenantId, providerId).orElseThrow(
                () -> ModelProviderException.notFound(providerId));
        boolean next = !target.isFallback();
        if (next && !target.enabled()) {
            throw ModelProviderException.conflict("服务商已停用，启用后才能设为备用");
        }
        jdbc.update("UPDATE inloe_model_provider SET is_fallback = 0 WHERE tenant_id = ?", tenantId);
        if (next) {
            jdbc.update("UPDATE inloe_model_provider SET is_fallback = 1 WHERE tenant_id = ? AND provider_id = ?",
                    tenantId, providerId);
        }
        return view(find(tenantId, providerId).orElseThrow(
                () -> ModelProviderException.notFound(providerId)));
    }

    @Transactional
    public void delete(String tenantId, String providerId) {
        int deleted = jdbc.update(
                "DELETE FROM inloe_model_provider WHERE tenant_id = ? AND provider_id = ?",
                tenantId, providerId);
        if (deleted == 0) {
            throw ModelProviderException.notFound(providerId);
        }
    }

    public String decryptKey(Provider provider) {
        if (provider.apiKeyCipher() == null || provider.apiKeyCipher().isBlank()) {
            return null;
        }
        return cipher.decrypt(provider.apiKeyCipher());
    }

    public boolean secretConfigured() {
        return cipher.configured();
    }

    public Map<String, Object> view(Provider provider) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("providerId", provider.providerId());
        view.put("displayName", provider.displayName());
        view.put("apiProtocol", provider.apiProtocol());
        view.put("baseUrl", provider.baseUrl());
        view.put("models", provider.models());
        view.put("defaultModel", provider.defaultModel());
        view.put("isDefault", provider.isDefault());
        view.put("isFallback", provider.isFallback());
        view.put("enabled", provider.enabled());
        view.put("hasApiKey", provider.apiKeyCipher() != null && !provider.apiKeyCipher().isBlank());
        view.put("keySuffix", keySuffix(provider));
        view.put("updatedBy", provider.updatedBy());
        view.put("updatedAt", provider.updatedAt());
        return view;
    }

    private String keySuffix(Provider provider) {
        String key;
        try {
            key = decryptKey(provider);
        } catch (ModelProviderException e) {
            // 密钥轮换后旧密文无法解密：列表仍可展示，提示重新保存该服务商
            return null;
        }
        if (key == null) {
            return null;
        }
        return key.length() <= 4 ? "****" : "****" + key.substring(key.length() - 4);
    }

    private Provider map(ResultSet rs) throws SQLException {
        Timestamp updatedAt = rs.getTimestamp("updated_at");
        return new Provider(
                rs.getString("provider_id"),
                rs.getString("display_name"),
                rs.getString("api_protocol"),
                rs.getString("base_url"),
                rs.getString("api_key_cipher"),
                readModels(rs.getString("models_json")),
                rs.getString("default_model"),
                rs.getBoolean("is_default"),
                rs.getBoolean("is_fallback"),
                rs.getBoolean("enabled"),
                rs.getString("updated_by"),
                updatedAt == null ? null : updatedAt.toInstant().toString());
    }

    private List<String> readModels(String raw) {
        if (raw == null || raw.isBlank()) {
            return new ArrayList<>();
        }
        try {
            return new ArrayList<>(json.readValue(raw, new TypeReference<List<String>>() { }));
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    private String writeJson(List<String> models) {
        try {
            return json.writeValueAsString(models);
        } catch (Exception e) {
            throw new IllegalArgumentException("模型列表序列化失败", e);
        }
    }

    private static List<String> normalizeModels(List<String> models, String defaultModel) {
        Set<String> unique = new LinkedHashSet<>();
        if (models != null) {
            for (String model : models) {
                String trimmed = trimToNull(model);
                if (trimmed != null) {
                    unique.add(trimmed);
                }
            }
        }
        String fallback = trimToNull(defaultModel);
        if (fallback != null) {
            unique.add(fallback);
        }
        if (unique.isEmpty()) {
            throw ModelProviderException.badRequest("至少填写一个模型名");
        }
        if (unique.size() > 20) {
            throw ModelProviderException.badRequest("最多配置 20 个模型");
        }
        return new ArrayList<>(unique);
    }

    private static String validateProviderId(String providerId) {
        String value = trimToNull(providerId);
        if (value == null || !value.matches("[a-z0-9][a-z0-9_-]{1,31}")) {
            throw ModelProviderException.badRequest("服务商标识只能是小写字母、数字、- 或 _，2-32 位");
        }
        return value;
    }

    private static String normalizeProtocol(String protocol) {
        String value = trimToNull(protocol);
        if (value == null || !PROTOCOLS.contains(value)) {
            throw ModelProviderException.badRequest("接入协议只支持 openai-completions 或 deepseek-official");
        }
        return value;
    }

    private static String requireBaseUrl(String baseUrl) {
        if (baseUrl == null) {
            throw ModelProviderException.badRequest("OpenAI 兼容端点必须填写 Base URL");
        }
        URI uri;
        try {
            uri = URI.create(baseUrl);
        } catch (IllegalArgumentException e) {
            throw ModelProviderException.badRequest("Base URL 不是合法地址");
        }
        String scheme = uri.getScheme();
        if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme) || uri.getHost() == null) {
            throw ModelProviderException.badRequest("Base URL 需以 http:// 或 https:// 开头");
        }
        return baseUrl;
    }

    private static String requireText(String value, String field) {
        String trimmed = trimToNull(value);
        if (trimmed == null) {
            throw ModelProviderException.badRequest(field + "不能为空");
        }
        return trimmed;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
