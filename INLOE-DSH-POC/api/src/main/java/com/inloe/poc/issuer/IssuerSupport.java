package com.inloe.poc.issuer;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.inloe.poc.auth.PilotUserPrincipal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 招标侧服务层共用小工具：ID、时间、JSON、角色守卫、截断。 */
final class IssuerSupport {

    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private IssuerSupport() {
    }

    /** CHAR(26) 主键：UUID 去横线截 26 位（与 RuleReleaseService 口径一致）。 */
    static String newId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 26);
    }

    static String sha256(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest((text == null ? "" : text).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** DB DATETIME(3)（Asia/Shanghai）→ Instant；兼容 Timestamp/LocalDateTime/String。 */
    static Instant toInstant(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Timestamp ts) {
            return ts.toLocalDateTime().atZone(ZONE).toInstant();
        }
        if (value instanceof LocalDateTime ldt) {
            return ldt.atZone(ZONE).toInstant();
        }
        if (value instanceof java.util.Date date) {
            return date.toInstant();
        }
        try {
            return LocalDateTime.parse(value.toString().replace(' ', 'T')).atZone(ZONE).toInstant();
        } catch (RuntimeException e) {
            return null;
        }
    }

    static String trunc(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    static String str(Object value) {
        return value == null ? null : value.toString();
    }

    static int intVal(Object value, int fallback) {
        return value instanceof Number n ? n.intValue() : fallback;
    }

    static boolean boolVal(Object value) {
        if (value instanceof Boolean b) {
            return b;
        }
        return value instanceof Number n && n.intValue() != 0;
    }

    static String toJson(ObjectMapper mapper, Object value) {
        if (value == null) {
            return null;
        }
        try {
            return mapper.writeValueAsString(value);
        } catch (Exception e) {
            throw IssuerApiException.validation("JSON 序列化失败：" + e.getMessage());
        }
    }

    static List<String> jsonStringList(ObjectMapper mapper, Object value) {
        if (value == null) {
            return List.of();
        }
        String text = value.toString().trim();
        if (text.isEmpty()) {
            return List.of();
        }
        try {
            List<Object> raw = mapper.readValue(text, new TypeReference<List<Object>>() { });
            return raw.stream().map(String::valueOf).toList();
        } catch (Exception e) {
            return List.of(text);
        }
    }

    static Map<String, Object> jsonMap(ObjectMapper mapper, Object value) {
        if (value == null) {
            return Map.of();
        }
        try {
            return mapper.readValue(value.toString(), new TypeReference<Map<String, Object>>() { });
        } catch (Exception e) {
            return Map.of();
        }
    }

    static int page(Integer page) {
        return page == null || page < 1 ? 1 : page;
    }

    static int size(Integer size) {
        if (size == null || size < 1) {
            return 20;
        }
        return Math.min(size, 100);
    }

    // ------------------------------------------------------------------ 角色守卫
    // 映射（dev-plan §1.1）：经办=SUBMITTER、审核人=APPROVER、合规审计=ANALYST（只读）、
    // 管理员=ADMIN；供应商 SUPPLIER 不进招标侧工作台。

    static void requireWorkbench(PilotUserPrincipal user) {
        if (user == null) {
            throw IssuerApiException.forbidden("请先登录");
        }
        if ("SUPPLIER".equals(user.role())) {
            throw IssuerApiException.forbidden("供应商角色不进招标侧工作台");
        }
    }

    static void requireWritable(PilotUserPrincipal user) {
        requireWorkbench(user);
        if ("ANALYST".equals(user.role())) {
            throw IssuerApiException.forbidden("合规审计为只读角色，不可修改审查数据");
        }
    }

    static void requireRuleAdmin(PilotUserPrincipal user) {
        requireWorkbench(user);
        if (!"ADMIN".equals(user.role())) {
            throw IssuerApiException.forbidden("规则库写操作仅管理员（issuer:rule-admin）");
        }
    }

    static boolean isAdmin(PilotUserPrincipal user) {
        return "ADMIN".equals(user.role());
    }
}
