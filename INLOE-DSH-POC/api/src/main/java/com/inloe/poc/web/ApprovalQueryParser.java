package com.inloe.poc.web;

import com.inloe.poc.auth.PilotUserPrincipal;
import java.util.regex.Pattern;
import org.springframework.security.access.AccessDeniedException;

/**
 * 审批待办范围收敛：仅审批人与管理员可查；审批人固定本人项目并排除本人创建的任务。
 */
final class ApprovalQueryParser {

    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final Pattern CURSOR = Pattern.compile("[-A-Za-z0-9_.:+|]{1,200}");
    private static final int DEFAULT_LIMIT = 20;
    private static final int MAX_LIMIT = 100;

    private ApprovalQueryParser() {
    }

    static ApprovalQuery parse(Integer limit, String projectId, String cursor, PilotUserPrincipal user) {
        boolean admin = "ADMIN".equals(user.role());
        if (!admin && !"APPROVER".equals(user.role())) {
            throw new AccessDeniedException("只有审批人或管理员可以查看待办");
        }
        int size = limit == null ? DEFAULT_LIMIT : limit;
        if (size < 1 || size > MAX_LIMIT) {
            throw new InvalidQueryException("limit 必须在 1 到 " + MAX_LIMIT + " 之间");
        }
        String project = blankToNull(projectId);
        if (project != null && !ID.matcher(project).matches()) {
            throw new InvalidQueryException("projectId 仅允许字母、数字、下划线和连字符，长度 1-64");
        }
        String value = blankToNull(cursor);
        if (value != null && !CURSOR.matcher(value).matches()) {
            throw new InvalidQueryException("cursor 格式非法");
        }

        String scope;
        String exclude = null;
        if (admin) {
            scope = project;
        } else {
            if (user.projectId() == null) {
                throw new AccessDeniedException("账号未绑定项目，不能查看审批待办");
            }
            if (project != null && !project.equals(user.projectId())) {
                throw new AccessDeniedException("不能查看其他项目的审批待办");
            }
            scope = user.projectId();
            exclude = user.userId();
        }
        return new ApprovalQuery(user.tenantId(), scope, value, size, exclude);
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
