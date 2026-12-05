package com.inloe.poc.web;

import com.inloe.poc.gateway.AgentGatewayClient;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * 审批待办只读：数据以网关为唯一来源，不做本地缓存或双写。
 */
@Service
public class ApprovalService {

    private final AgentGatewayClient gateway;

    public ApprovalService(AgentGatewayClient gateway) {
        this.gateway = gateway;
    }

    public Map<String, Object> list(ApprovalQuery query) {
        Map<String, Object> response = gateway.listApprovals(
                query.tenantId(), query.projectId(), query.cursor(), query.limit(), query.excludeCreator());
        Object raw = response.get("items");
        List<Map<String, Object>> items = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> map) {
                    Map<String, Object> copy = new LinkedHashMap<>();
                    map.forEach((k, v) -> copy.put(String.valueOf(k), v));
                    copy.put("waitingMinutes", waitingMinutes(copy.get("requestedAt")));
                    items.add(copy);
                }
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
