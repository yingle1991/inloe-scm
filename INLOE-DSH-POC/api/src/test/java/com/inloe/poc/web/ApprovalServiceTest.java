package com.inloe.poc.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.inloe.poc.gateway.AgentGatewayClient;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ApprovalServiceTest {

    private final AgentGatewayClient gateway = mock(AgentGatewayClient.class);
    private final ApprovalService service = new ApprovalService(gateway);

    @Test
    void addsWaitingMinutesAndKeepsPagingFields() {
        String requestedAt = Instant.now().minus(30, ChronoUnit.MINUTES).toString();
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("approvalId", "apr_1");
        item.put("taskId", "task_1");
        item.put("requestedAt", requestedAt);
        when(gateway.listApprovals("tenant_001", "project_001", "cursor-1", 10, "usr_approver"))
                .thenReturn(Map.of(
                        "items", List.of(item),
                        "hasMore", true,
                        "nextCursor", "cursor-2"));

        Map<String, Object> response = service.list(
                new ApprovalQuery("tenant_001", "project_001", "cursor-1", 10, "usr_approver"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) response.get("items");
        assertThat(items).hasSize(1);
        assertThat(items.get(0)).containsEntry("approvalId", "apr_1");
        assertThat((Long) items.get(0).get("waitingMinutes")).isBetween(29L, 31L);
        assertThat(response).containsEntry("hasMore", true).containsEntry("nextCursor", "cursor-2");
        verify(gateway).listApprovals("tenant_001", "project_001", "cursor-1", 10, "usr_approver");
    }

    @Test
    void toleratesMissingOrMalformedItems() {
        when(gateway.listApprovals("tenant_001", null, null, 20, null))
                .thenReturn(Map.of("items", List.of(Map.of("approvalId", "apr_2", "requestedAt", "bad"))));

        Map<String, Object> response = service.list(
                new ApprovalQuery("tenant_001", null, null, 20, null));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) response.get("items");
        assertThat(items.get(0)).containsEntry("waitingMinutes", 0L);
        assertThat(response).containsEntry("hasMore", false).containsEntry("nextCursor", null);
    }
}
