package com.inloe.poc.data;

import com.inloe.poc.model.ModelProviderException;
import com.inloe.poc.model.SecretCipher;
import java.net.URI;
import java.sql.Timestamp;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 租户 → 企业数仓凭证存储：令牌以 AES-256-GCM 密文落库，读取时按租户解密。
 * 未配置的租户由 DataMcpClient 回退到全局 INLOE_DATA_MCP_TOKEN。
 */
@Repository
public class DataCredentialStore implements DataCredentialResolver {

    private static final int MAX_NAME = 128;
    private static final int MAX_CODE = 64;
    private static final int MAX_URL = 255;

    private final JdbcTemplate jdbc;
    private final SecretCipher cipher;
    private final DataMcpProperties props;

    public DataCredentialStore(JdbcTemplate jdbc, SecretCipher cipher, DataMcpProperties props) {
        this.jdbc = jdbc;
        this.cipher = cipher;
        this.props = props;
    }

    public record SaveRequest(
            String companyName,
            String companyCode,
            String token,
            String baseUrl,
            boolean clearToken,
            boolean enabled) {
    }

    @Override
    public Optional<DataCredential> find(String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            return Optional.empty();
        }
        List<DataCredential> rows = jdbc.query(
                "SELECT tenant_id, company_name, company_code, token_cipher, base_url, enabled"
                        + " FROM inloe_data_credential WHERE tenant_id = ?",
                (rs, i) -> new DataCredential(
                        rs.getString("tenant_id"),
                        rs.getString("company_name"),
                        rs.getString("company_code"),
                        decrypt(rs.getString("token_cipher")),
                        rs.getString("base_url"),
                        rs.getBoolean("enabled")),
                tenantId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public Optional<DataCredential> findOrg(String orgId) {
        if (orgId == null || orgId.isBlank()) {
            return Optional.empty();
        }
        List<DataCredential> rows = jdbc.query(
                "SELECT tenant_id, company_name, company_code, token_cipher, base_url, enabled"
                        + " FROM inloe_org_data_credential WHERE org_id = ?",
                (rs, i) -> new DataCredential(
                        rs.getString("tenant_id"),
                        rs.getString("company_name"),
                        rs.getString("company_code"),
                        decrypt(rs.getString("token_cipher")),
                        rs.getString("base_url"),
                        rs.getBoolean("enabled")),
                orgId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public Optional<Map<String, Object>> orgView(String tenantId, String orgId) {
        if (orgId == null || orgId.isBlank()) {
            return Optional.empty();
        }
        List<Map<String, Object>> rows = jdbc.query(
                "SELECT * FROM inloe_org_data_credential WHERE org_id = ? AND tenant_id = ?",
                (rs, i) -> {
                    Map<String, Object> view = new LinkedHashMap<>();
                    view.put("orgId", rs.getString("org_id"));
                    view.put("companyName", rs.getString("company_name"));
                    view.put("companyCode", rs.getString("company_code"));
                    view.put("baseUrl", rs.getString("base_url"));
                    view.put("enabled", rs.getBoolean("enabled"));
                    String sealed = rs.getString("token_cipher");
                    view.put("hasToken", sealed != null && !sealed.isBlank());
                    view.put("tokenSuffix", tokenSuffix(sealed));
                    view.put("updatedBy", rs.getString("updated_by"));
                    Timestamp updatedAt = rs.getTimestamp("updated_at");
                    view.put("updatedAt", updatedAt == null ? null : updatedAt.toInstant().toString());
                    return view;
                },
                orgId, tenantId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public Map<String, Object> saveOrg(String tenantId, String orgId, String actor, SaveRequest request) {
        if (orgId == null || orgId.isBlank()) {
            throw DataCredentialException.badRequest("缺少组织信息，无法保存数据凭证");
        }
        String companyName = requireText(request.companyName(), "企业名称", MAX_NAME);
        String companyCode = trimToNull(request.companyCode());
        if (companyCode != null && companyCode.length() > MAX_CODE) {
            throw DataCredentialException.badRequest("企业编码过长（最多 " + MAX_CODE + " 字符）");
        }
        String baseUrl = normalizeBaseUrl(request.baseUrl());
        Optional<Map<String, Object>> existing = orgView(tenantId, orgId);
        boolean hadToken = existing.map(v -> Boolean.TRUE.equals(v.get("hasToken"))).orElse(false);
        String sealed;
        if (request.clearToken()) {
            sealed = null;
        } else if (request.token() != null && !request.token().isBlank()) {
            sealed = encrypt(request.token().trim());
        } else if (hadToken) {
            sealed = jdbc.queryForObject(
                    "SELECT token_cipher FROM inloe_org_data_credential WHERE org_id = ?",
                    String.class, orgId);
        } else {
            throw DataCredentialException.badRequest("首次配置必须填写企业只读令牌；令牌由数仓运营按组织签发");
        }
        if (existing.isPresent()) {
            jdbc.update("UPDATE inloe_org_data_credential SET company_name = ?, company_code = ?,"
                            + " token_cipher = ?, base_url = ?, enabled = ?, updated_by = ?,"
                            + " updated_at = CURRENT_TIMESTAMP(3) WHERE org_id = ? AND tenant_id = ?",
                    companyName, companyCode, sealed, baseUrl, request.enabled(), actor, orgId, tenantId);
        } else {
            jdbc.update("INSERT INTO inloe_org_data_credential (org_id, tenant_id, company_name, company_code,"
                            + " token_cipher, base_url, enabled, created_by, updated_by)"
                            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    orgId, tenantId, companyName, companyCode, sealed, baseUrl, request.enabled(), actor, actor);
        }
        return orgView(tenantId, orgId).orElseThrow(
                () -> DataCredentialException.unavailable("组织数据凭证保存后读取失败，请刷新重试"));
    }

    public Optional<String> companyName(String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            return Optional.empty();
        }
        List<String> rows = jdbc.query(
                "SELECT company_name FROM inloe_data_credential WHERE tenant_id = ?",
                (rs, i) -> rs.getString("company_name"),
                tenantId);
        return rows.isEmpty() ? Optional.empty() : Optional.ofNullable(rows.get(0));
    }

    /** 未配置企业凭证时展示的默认口径名称（POC 默认租户）。 */
    public String defaultCompanyName() {
        String name = props.companyName();
        return name == null || name.isBlank() ? "本公司" : name.trim();
    }

    public Optional<Map<String, Object>> view(String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            return Optional.empty();
        }
        List<Map<String, Object>> rows = jdbc.query(
                "SELECT * FROM inloe_data_credential WHERE tenant_id = ?",
                (rs, i) -> {
                    Map<String, Object> view = new LinkedHashMap<>();
                    view.put("tenantId", rs.getString("tenant_id"));
                    view.put("companyName", rs.getString("company_name"));
                    view.put("companyCode", rs.getString("company_code"));
                    view.put("baseUrl", rs.getString("base_url"));
                    view.put("enabled", rs.getBoolean("enabled"));
                    String sealed = rs.getString("token_cipher");
                    view.put("hasToken", sealed != null && !sealed.isBlank());
                    view.put("tokenSuffix", tokenSuffix(sealed));
                    view.put("updatedBy", rs.getString("updated_by"));
                    Timestamp updatedAt = rs.getTimestamp("updated_at");
                    view.put("updatedAt", updatedAt == null ? null : updatedAt.toInstant().toString());
                    return view;
                },
                tenantId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public Map<String, Object> save(String tenantId, String actor, SaveRequest request) {
        if (tenantId == null || tenantId.isBlank()) {
            throw DataCredentialException.badRequest("缺少租户信息，无法保存企业数据凭证");
        }
        String companyName = requireText(request.companyName(), "企业名称", MAX_NAME);
        String companyCode = trimToNull(request.companyCode());
        if (companyCode != null && companyCode.length() > MAX_CODE) {
            throw DataCredentialException.badRequest("企业编码过长（最多 " + MAX_CODE + " 字符）");
        }
        String baseUrl = normalizeBaseUrl(request.baseUrl());
        Optional<Map<String, Object>> existing = view(tenantId);
        boolean hadToken = existing.map(v -> Boolean.TRUE.equals(v.get("hasToken"))).orElse(false);

        String sealed;
        if (request.clearToken()) {
            sealed = null;
        } else if (request.token() != null && !request.token().isBlank()) {
            sealed = encrypt(request.token().trim());
        } else {
            if (!hadToken) {
                throw DataCredentialException.badRequest(
                        "首次配置必须填写企业只读令牌；令牌由数仓运营按企业签发");
            }
            sealed = jdbc.queryForObject(
                    "SELECT token_cipher FROM inloe_data_credential WHERE tenant_id = ?",
                    String.class, tenantId);
        }

        if (existing.isPresent()) {
            jdbc.update("UPDATE inloe_data_credential SET company_name = ?, company_code = ?,"
                            + " token_cipher = ?, base_url = ?, enabled = ?,"
                            + " updated_by = ?, updated_at = CURRENT_TIMESTAMP(3)"
                            + " WHERE tenant_id = ?",
                    companyName, companyCode, sealed, baseUrl, request.enabled(), actor, tenantId);
        } else {
            jdbc.update("INSERT INTO inloe_data_credential (tenant_id, company_name, company_code,"
                            + " token_cipher, base_url, enabled, created_by, updated_by)"
                            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                    tenantId, companyName, companyCode, sealed, baseUrl, request.enabled(), actor, actor);
        }
        return view(tenantId).orElseThrow(
                () -> DataCredentialException.unavailable("企业数据凭证保存后读取失败，请刷新重试"));
    }

    public boolean secretConfigured() {
        return cipher.configured();
    }

    private String decrypt(String sealed) {
        if (sealed == null || sealed.isBlank()) {
            return null;
        }
        try {
            return cipher.decrypt(sealed);
        } catch (ModelProviderException e) {
            throw new DataCredentialException("DATA_CREDENTIAL_CIPHER_INVALID",
                    org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR,
                    "企业令牌解密失败（INLOE_SECRET_KEY 可能已变更），请管理员重新录入");
        }
    }

    private String encrypt(String token) {
        try {
            return cipher.encrypt(token);
        } catch (ModelProviderException e) {
            throw DataCredentialException.unavailable(
                    "未配置 INLOE_SECRET_KEY，无法加密保存企业令牌，请先由运维注入");
        }
    }

    private String tokenSuffix(String sealed) {
        if (sealed == null || sealed.isBlank()) {
            return null;
        }
        try {
            String token = decrypt(sealed);
            if (token == null) {
                return null;
            }
            return token.length() <= 4 ? "****" : "****" + token.substring(token.length() - 4);
        } catch (DataCredentialException e) {
            // 密钥轮换后旧密文无法解密：仍展示已保存状态，提示重新录入
            return "****";
        }
    }

    private static String requireText(String value, String label, int max) {
        String text = trimToNull(value);
        if (text == null) {
            throw DataCredentialException.badRequest(label + "不能为空");
        }
        if (text.length() > max) {
            throw DataCredentialException.badRequest(label + "过长（最多 " + max + " 字符）");
        }
        return text;
    }

    private static String normalizeBaseUrl(String value) {
        String url = trimToNull(value);
        if (url == null) {
            return null;
        }
        if (url.length() > MAX_URL) {
            throw DataCredentialException.badRequest("数仓地址过长（最多 " + MAX_URL + " 字符）");
        }
        try {
            URI uri = URI.create(url);
            String scheme = uri.getScheme();
            if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme) || uri.getHost() == null) {
                throw DataCredentialException.badRequest("数仓地址须为 http(s) 完整 URL");
            }
        } catch (IllegalArgumentException e) {
            throw DataCredentialException.badRequest("数仓地址格式不正确");
        }
        return url;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String text = value.trim();
        return text.isEmpty() ? null : text;
    }
}
