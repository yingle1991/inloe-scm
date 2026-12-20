package com.inloe.poc.bid.tools;

import com.inloe.poc.bid.BidConstants;
import com.inloe.poc.persistence.TaskPersistence;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 工具分发：验令牌 → 查工具 → 角色门槛 → 参数白名单 → 执行 → 审计。
 * 审计对象为工具名，actor 为任务标识；参数只记键名，不落值。
 */
@Component
public class BidToolDispatcher {

    private static final Logger log = LoggerFactory.getLogger(BidToolDispatcher.class);

    private final BidToolRegistry registry;
    private final BidToolValidator validator;
    private final InternalTokenService tokens;
    private final TaskPersistence persistence;

    public BidToolDispatcher(BidToolRegistry registry, BidToolValidator validator,
            InternalTokenService tokens, TaskPersistence persistence) {
        this.registry = registry;
        this.validator = validator;
        this.tokens = tokens;
        this.persistence = persistence;
    }

    public Map<String, Object> schema(String authorization) {
        tokens.verify(bearer(authorization));
        return registry.schema();
    }

    public Map<String, Object> invoke(String authorization, String toolName, Map<String, Object> params) {
        InternalTokenService.Claims claims = tokens.verify(bearer(authorization));
        BidTool tool = registry.require(toolName);
        BidToolSpec spec = tool.spec();
        if (!spec.level().allows(claims.role())) {
            BidToolException denied = BidToolException.forbidden(
                    "角色 " + claims.role() + " 无权调用 " + spec.name() + "（需要 " + spec.level().minRole() + "）");
            audit(claims, spec, "DENIED", 0, denied.code(), params);
            throw denied;
        }
        if (!claims.kbScopeIds().isEmpty()
                && (spec.name().equals("inloe_kb_list") || spec.name().startsWith("inloe_video_"))) {
            BidToolException denied = BidToolException.forbidden(
                    "任务已绑定唯一知识库，禁止调用 " + spec.name());
            audit(claims, spec, "DENIED", 0, denied.code(), params);
            throw denied;
        }
        if ((spec.name().equals("inloe_db_query") || spec.name().equals("inloe_ledger_query"))
                && claims.kbScopeIds().isEmpty()) {
            BidToolException denied = BidToolException.forbidden(
                    spec.name() + " 仅限绑定知识库的行业方案任务调用");
            audit(claims, spec, "DENIED", 0, denied.code(), params);
            throw denied;
        }
        if ((spec.name().equals("inloe_data_describe") || spec.name().equals("inloe_data_query"))
                && claims.kbScopeIds().isEmpty()) {
            BidToolException denied = new BidToolException(403, "DATAHUB_FORBIDDEN",
                    spec.name() + " 仅限绑定知识库的行业方案任务调用");
            audit(claims, spec, "DENIED", 0, denied.code(), params);
            throw denied;
        }
        long start = System.nanoTime();
        try {
            validator.validate(spec, params);
            Map<String, Object> result = tool.execute(
                    new BidToolContext(claims.tenantId(), claims.orgId(), claims.projectId(),
                            claims.taskId(), claims.role(), claims.kbScopeIds(), claims.userId()),
                    params == null ? Map.of() : params);
            long elapsed = elapsedMs(start);
            audit(claims, spec, "OK", elapsed, null, params);
            Map<String, Object> response = new LinkedHashMap<>();
            response.put("schemaVersion", BidConstants.SCHEMA_VERSION);
            response.put("tool", spec.name());
            response.put("elapsedMs", elapsed);
            response.put("result", result == null ? Map.of() : result);
            return response;
        } catch (BidToolException e) {
            audit(claims, spec, "ERROR", elapsedMs(start), e.code(), params);
            throw e;
        } catch (RuntimeException e) {
            log.warn("工具执行失败：{}", spec.name(), e);
            audit(claims, spec, "ERROR", elapsedMs(start), BidToolException.EXEC_FAILED, params);
            throw BidToolException.failed("工具执行失败：" + spec.name());
        }
    }

    private void audit(InternalTokenService.Claims claims, BidToolSpec spec, String status,
            long elapsedMs, String errorCode, Map<String, Object> params) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("projectId", claims.projectId() == null ? "" : claims.projectId());
        detail.put("role", claims.role());
        detail.put("level", spec.level().name());
        detail.put("status", status);
        detail.put("elapsedMs", elapsedMs);
        if (errorCode != null) {
            detail.put("errorCode", errorCode);
        }
        detail.put("paramKeys", String.join(",", params == null ? Map.<String, Object>of().keySet() : params.keySet()));
        String actor = claims.taskId() == null || claims.taskId().isBlank() ? "gateway" : claims.taskId();
        try {
            persistence.recordAudit(claims.tenantId(), actor, "AGENT", "BID_TOOL_INVOKED", spec.name(), detail);
        } catch (RuntimeException e) {
            log.warn("工具审计写入失败：{} {}", spec.name(), e.getMessage());
        }
    }

    private static String bearer(String authorization) {
        if (authorization == null || authorization.isBlank()) {
            throw BidToolException.unauthorized(BidToolException.TOKEN_MISSING, "缺少 Authorization 头");
        }
        String value = authorization.trim();
        if (!value.regionMatches(true, 0, "Bearer ", 0, 7)) {
            throw BidToolException.unauthorized(BidToolException.TOKEN_MISSING, "Authorization 须为 Bearer 令牌");
        }
        return value.substring(7).trim();
    }

    private static long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }
}
