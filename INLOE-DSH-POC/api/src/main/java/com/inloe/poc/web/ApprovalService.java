package com.inloe.poc.web;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.gateway.AgentGatewayClient;
import com.inloe.poc.org.OrgScope;
import com.inloe.poc.org.OrgScopeService;
import com.inloe.poc.persistence.TaskPersistence;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * 审批待办只读：数据以网关为唯一来源；非管理员按任务所属组织二次过滤。
 */
@Service
public class ApprovalService {

    private final AgentGatewayClient gateway;
    private final TaskPersistence persistence;
    private final OrgScopeService orgScope;

    public ApprovalService(AgentGatewayClient gateway) {
        this(gateway, null, null);
    }

    @Autowired
    public ApprovalService(AgentGatewayClient gateway, TaskPersistence persistence, OrgScopeService orgScope) {
        this.gateway = gateway;
        this.persistence = persistence;
        this.orgScope = orgScope;
    }

    public Map<String, Object> list(ApprovalQuery query) {
        return list(query, null);
    }

    public Map<String, Object> list(ApprovalQuery query, PilotUserPrincipal user) {
        Map<String, Object> response = gateway.listApprovals(
                query.tenantId(), query.projectId(), query.cursor(), query.limit(), query.excludeCreator());
        Object raw = response.get("items");
        List<Map<String, Object>> items = new ArrayList<>();
        List<Map<String, Object>> candidates = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> map) {
                    Map<String, Object> copy = new LinkedHashMap<>();
                    map.forEach((k, v) -> copy.put(String.valueOf(k), v));
                    copy.put("waitingMinutes", waitingMinutes(copy.get("requestedAt")));
                    candidates.add(copy);
                }
            }
        }
        OrgScope scope = user == null || orgScope == null ? null : orgScope.scopeFor(user);
        Map<String, String> taskOrgs = scope == null || scope.all() || persistence == null
                ? Map.of()
                : persistence.taskOrgIds(candidates.stream()
                        .map(item -> item.get("taskId"))
                        .filter(java.util.Objects::nonNull)
                        .map(String::valueOf)
                        .toList());
        for (Map<String, Object> item : candidates) {
            if (scope == null || scope.all()) {
                items.add(item);
                continue;
            }
            String orgId = taskOrgs.get(String.valueOf(item.get("taskId")));
            if (orgScope.canSeeData(user, orgId)) {
                items.add(item);
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", items);
        result.put("hasMore", Boolean.TRUE.equals(response.get("hasMore")));
        result.put("nextCursor", response.get("nextCursor"));
        return result;
    }

    private static long waitingMinutes(Object requestedAt) {
        if (requestedAt == null) {
            return 0;
        }
        try {
            long minutes = Duration.between(Instant.parse(String.valueOf(requestedAt)), Instant.now()).toMinutes();
            return Math.max(0, minutes);
        } catch (RuntimeException e) {
            return 0;
        }
    }
}
