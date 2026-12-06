package com.inloe.poc.web;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.persistence.AuditQuery;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.security.access.AccessDeniedException;

/**
 * 审计查询参数校验与数据范围收敛：管理员本租户全部，其他角色只能查本人。
 */
final class AuditQueryParser {

    private static final Pattern ACTOR = Pattern.compile("[A-Za-z0-9_.@-]{1,64}");
    private static final Pattern ACTION = Pattern.compile("[A-Z][A-Z0-9_]{0,47}");
    private static final Pattern OBJECT = Pattern.compile("[A-Za-z0-9_.:-]{1,128}");
    private static final int DEFAULT_SIZE = 20;
    private static final int MAX_SIZE = 100;
    private static final int EXPORT_SIZE = 10000;

    private AuditQueryParser() {
    }

    static AuditQuery parse(
            Integer page,
            Integer size,
            String actor,
            String action,
            String object,
            String from,
            String to,
            PilotUserPrincipal user) {
        int p = page == null ? 1 : page;
        int s = size == null ? DEFAULT_SIZE : size;
        if (p < 1) {
            throw new InvalidQueryException("page 必须大于等于 1");
        }
        if (s < 1 || s > MAX_SIZE) {
            throw new InvalidQueryException("size 必须在 1 到 " + MAX_SIZE + " 之间");
        }
        String actorFilter = blankToNull(actor);
        if (actorFilter != null && !ACTOR.matcher(actorFilter).matches()) {
            throw new InvalidQueryException("actor 仅允许字母、数字、下划线、点、@ 和连字符，长度 1-64");
        }
        String actionFilter = blankToNull(action);
        if (actionFilter != null) {
            actionFilter = actionFilter.toUpperCase(Locale.ROOT);
            if (!ACTION.matcher(actionFilter).matches()) {
                throw new InvalidQueryException("action 仅允许大写字母、数字和下划线，长度 1-48");
            }
        }
        String objectFilter = blankToNull(object);
        if (objectFilter != null && !OBJECT.matcher(objectFilter).matches()) {
            throw new InvalidQueryException("object 仅允许字母、数字、下划线、点、冒号和连字符，长度 1-128");
        }
        LocalDate fromDate = parseDate(from, "from");
        LocalDate toDate = parseDate(to, "to");
        if (fromDate != null && toDate != null && fromDate.isAfter(toDate)) {
            throw new InvalidQueryException("from 不能晚于 to");
        }

        return new AuditQuery(
                user.tenantId(),
                scopedActor(actorFilter, user),
                actionFilter,
                objectFilter,
                fromDate,
                toDate,
                p,
                s);
    }

    /**
     * 导出参数：仅管理员可用，复用列表校验，固定第一页与导出上限。
     */
    static AuditQuery parseExport(
            String actor,
            String action,
            String object,
            String from,
            String to,
            PilotUserPrincipal user) {
        if (!"ADMIN".equals(user.role())) {
            throw new AccessDeniedException("仅管理员可导出审计");
        }
        AuditQuery validated =
                parse(1, MAX_SIZE, actor, action, object, from, to, user);
        return new AuditQuery(
                validated.tenantId(),
                validated.actor(),
                validated.action(),
                validated.object(),
                validated.from(),
                validated.to(),
                1,
                EXPORT_SIZE);
    }

    private static String scopedActor(String requested, PilotUserPrincipal user) {
        if ("ADMIN".equals(user.role())) {
            return requested;
        }
        if (requested != null && !requested.equals(user.userId())) {
            throw new AccessDeniedException("只能查询本人的审计记录");
        }
        return user.userId();
    }

    private static LocalDate parseDate(String raw, String name) {
        String value = blankToNull(raw);
        if (value == null) {
            return null;
        }
        try {
            return LocalDate.parse(value);
        } catch (DateTimeParseException e) {
            throw new InvalidQueryException(name + " 必须是 yyyy-MM-dd");
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    static final class InvalidQueryException extends RuntimeException {
        InvalidQueryException(String message) {
            super(message);
        }
    }
}
