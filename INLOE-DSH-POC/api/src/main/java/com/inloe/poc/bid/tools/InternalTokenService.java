package com.inloe.poc.bid.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.inloe.poc.config.InternalApiProperties;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 任务级内部令牌：v1.<b64url(payload)>.<b64url(hmacSHA256)>。
 * payload 含 tenantId/projectId/taskId/role/exp，绑定单一知识库的任务额外含 kbScopeIds。
 */
@Component
public class InternalTokenService {

    private static final Logger log = LoggerFactory.getLogger(InternalTokenService.class);
    private static final String PREFIX = "v1";
    private static final String HMAC = "HmacSHA256";
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64D = Base64.getUrlDecoder();

    private final ObjectMapper mapper;
    private final byte[] secret;
    private final int clockSkewSeconds;

    public InternalTokenService(ObjectMapper mapper, InternalApiProperties props) {
        this.mapper = mapper;
        this.clockSkewSeconds = props.clockSkewSeconds();
        String configured = props.tokenSecret();
        if (configured == null || configured.isBlank()) {
            byte[] random = new byte[32];
            new SecureRandom().nextBytes(random);
            this.secret = random;
            log.warn("inloe.internal.token-secret 未配置：本次启动使用随机密钥，跨进程内部调用不可用");
        } else {
            this.secret = configured.getBytes(StandardCharsets.UTF_8);
        }
    }

    public String mint(String tenantId, String projectId, String taskId, String role, Duration ttl) {
        return mint(tenantId, null, projectId, taskId, role, null, ttl);
    }

    public String mint(String tenantId, String orgId, String projectId, String taskId, String role,
            Duration ttl) {
        return mint(tenantId, orgId, projectId, taskId, role, null, ttl);
    }

    public String mint(String tenantId, String orgId, String projectId, String taskId, String role,
            List<String> kbScopeIds, Duration ttl) {
        return mint(tenantId, orgId, projectId, taskId, role, null, kbScopeIds, ttl);
    }

    public String mint(String tenantId, String orgId, String projectId, String taskId, String role,
            String userId, List<String> kbScopeIds, Duration ttl) {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("tenantId 不能为空");
        }
        ObjectNode payload = mapper.createObjectNode();
        payload.put("tenantId", tenantId);
        if (orgId != null && !orgId.isBlank()) {
            payload.put("orgId", orgId);
        }
        if (projectId != null) {
            payload.put("projectId", projectId);
        }
        payload.put("taskId", taskId == null ? "" : taskId);
        if (userId != null && !userId.isBlank()) {
            payload.put("userId", userId);
        }
        payload.put("role", role == null ? "viewer" : role);
        List<String> scope = normalizeScope(kbScopeIds);
        if (!scope.isEmpty()) {
            ArrayNode array = payload.putArray("kbScopeIds");
            scope.forEach(array::add);
        }
        payload.put("exp", Instant.now().plus(ttl).getEpochSecond());
        try {
            String body = B64.encodeToString(mapper.writeValueAsBytes(payload));
            return PREFIX + "." + body + "." + B64.encodeToString(sign(body));
        } catch (Exception e) {
            throw new IllegalStateException("令牌签发失败", e);
        }
    }

    public Claims verify(String token) {
        if (token == null || token.isBlank()) {
            throw BidToolException.unauthorized(BidToolException.TOKEN_MISSING, "缺少内部令牌");
        }
        String[] parts = token.split("\\.");
        if (parts.length != 3 || !PREFIX.equals(parts[0])) {
            throw BidToolException.unauthorized(BidToolException.TOKEN_INVALID, "令牌格式不正确");
        }
        byte[] expected = sign(parts[1]);
        byte[] actual;
        try {
            actual = B64D.decode(parts[2]);
        } catch (IllegalArgumentException e) {
            throw BidToolException.unauthorized(BidToolException.TOKEN_INVALID, "令牌签名不可解析");
        }
        if (!MessageDigest.isEqual(expected, actual)) {
            throw BidToolException.unauthorized(BidToolException.TOKEN_INVALID, "令牌签名校验失败");
        }
        JsonNode payload;
        try {
            payload = mapper.readTree(B64D.decode(parts[1]));
        } catch (Exception e) {
            throw BidToolException.unauthorized(BidToolException.TOKEN_INVALID, "令牌载荷不可解析");
        }
        String tenantId = payload.path("tenantId").asText("");
        long exp = payload.path("exp").asLong(0);
        if (tenantId.isBlank() || exp <= 0) {
            throw BidToolException.unauthorized(BidToolException.TOKEN_INVALID, "令牌缺少租户或有效期");
        }
        if (Instant.now().getEpochSecond() > exp + clockSkewSeconds) {
            throw BidToolException.unauthorized(BidToolException.TOKEN_EXPIRED, "内部令牌已过期");
        }
        List<String> kbScopeIds = new ArrayList<>();
        JsonNode scopeNode = payload.path("kbScopeIds");
        if (scopeNode.isArray()) {
            for (JsonNode item : scopeNode) {
                if (item.isTextual() && !item.asText().isBlank()
                        && !kbScopeIds.contains(item.asText().trim())) {
                    kbScopeIds.add(item.asText().trim());
                }
            }
        }
        return new Claims(tenantId,
                payload.path("orgId").isMissingNode() ? null : payload.path("orgId").asText(null),
                payload.path("projectId").isMissingNode() ? null : payload.path("projectId").asText(null),
                payload.path("taskId").asText(""),
                payload.path("role").asText("viewer"),
                exp,
                kbScopeIds,
                payload.path("userId").isMissingNode() ? null : payload.path("userId").asText(null));
    }

    private static List<String> normalizeScope(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        for (String id : raw) {
            if (id != null && !id.isBlank()) {
                ids.add(id.trim());
            }
        }
        return List.copyOf(ids);
    }

    private byte[] sign(String body) {
        try {
            Mac mac = Mac.getInstance(HMAC);
            mac.init(new SecretKeySpec(secret, HMAC));
            return mac.doFinal(body.getBytes(StandardCharsets.US_ASCII));
        } catch (Exception e) {
            throw new IllegalStateException("HMAC 计算失败", e);
        }
    }

    public record Claims(String tenantId, String orgId, String projectId, String taskId, String role,
            long exp, List<String> kbScopeIds, String userId) {

        public Claims {
            kbScopeIds = kbScopeIds == null ? List.of() : List.copyOf(kbScopeIds);
        }

        public Claims(String tenantId, String orgId, String projectId, String taskId, String role,
                long exp, List<String> kbScopeIds) {
            this(tenantId, orgId, projectId, taskId, role, exp, kbScopeIds, null);
        }

        public Claims(String tenantId, String orgId, String projectId, String taskId, String role,
                long exp) {
            this(tenantId, orgId, projectId, taskId, role, exp, List.of(), null);
        }
    }
}
