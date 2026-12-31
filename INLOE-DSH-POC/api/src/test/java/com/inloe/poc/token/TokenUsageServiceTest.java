package com.inloe.poc.token;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.model.ModelProviderStore;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class TokenUsageServiceTest {

    private final TokenUsageStore usageStore = mock(TokenUsageStore.class);
    private final TokenPricingStore pricingStore = mock(TokenPricingStore.class);
    private final ModelProviderStore providerStore = mock(ModelProviderStore.class);
    private final TokenUsageService service = new TokenUsageService(usageStore, pricingStore, providerStore);

    @Test
    void reportForUserOverridesAttributionAndCalculatesCostFromPriceSnapshot() {
        Map<String, TokenPricingStore.ModelPrice> prices = new LinkedHashMap<>();
        prices.put(TokenPricingStore.key("a100", "Qwen3"), new TokenPricingStore.ModelPrice(
                "a100", "Qwen3",
                new BigDecimal("2.000000"), new BigDecimal("8.000000"),
                new BigDecimal("1.000000"), new BigDecimal("1.500000"),
                "CNY", "usr_admin", "2026-12-30T10:00:00Z"));
        when(pricingStore.mapByModel("tenant_001")).thenReturn(prices);
        when(usageStore.insert(any())).thenReturn(true);

        PilotUserPrincipal user = principal();
        TokenUsageDtos.UsageEntry entry = new TokenUsageDtos.UsageEntry(
                "dsh_web", "spoofed_tenant", "spoofed_user", "spoofed_name", "spoofed_org",
                "spoofed_project", "task_1", "session_1", "writer", "a100", "Qwen3",
                1_000_000L, 500_000L, 200_000L, 100_000L, 50_000L,
                "raw-event-1", "2026-12-30T10:11:12.123+08:00");

        TokenUsageDtos.IngestResult result = service.reportForUser(
                user, new TokenUsageDtos.UsageBatchRequest(List.of(entry)));

        assertThat(result).isEqualTo(new TokenUsageDtos.IngestResult(1, 1, 0));
        ArgumentCaptor<TokenUsageStore.UsageRecord> captor =
                ArgumentCaptor.forClass(TokenUsageStore.UsageRecord.class);
        verify(usageStore).insert(captor.capture());
        TokenUsageStore.UsageRecord record = captor.getValue();
        assertThat(record.tenantId()).isEqualTo("tenant_001");
        assertThat(record.userId()).isEqualTo("usr_1");
        assertThat(record.username()).isEqualTo("alice");
        assertThat(record.orgId()).isEqualTo("org_1");
        assertThat(record.projectId()).isEqualTo("project_001");
        assertThat(record.source()).isEqualTo("dsh_web");
        assertThat(record.billable()).isTrue();
        assertThat(record.totalTokens()).isEqualTo(1_800_000L);
        assertThat(record.reasoningTokens()).isEqualTo(50_000L);
        assertThat(record.priced()).isTrue();
        assertThat(record.estimatedCost()).isEqualByComparingTo("6.35000000");
        assertThat(record.inputUnitPrice()).isEqualByComparingTo("2.000000");
        assertThat(record.eventKey()).hasSize(64);
        assertThat(record.occurredAt()).isEqualTo(LocalDateTime.of(2026, 12, 30, 10, 11, 12, 123_000_000));
    }

    @Test
    void unpricedModelIsStoredAsUnpricedWithNullCost() {
        when(pricingStore.mapByModel("tenant_001")).thenReturn(Map.of());
        when(usageStore.insert(any())).thenReturn(true);

        service.reportForUser(principal(), new TokenUsageDtos.UsageBatchRequest(List.of(
                new TokenUsageDtos.UsageEntry("dsh_web", null, null, null, null, null,
                        null, "s1", null, "unknown-provider", "unknown-model",
                        100L, 50L, 0L, 0L, 10L, null, "2026-12-30T10:00:00"))));

        ArgumentCaptor<TokenUsageStore.UsageRecord> captor =
                ArgumentCaptor.forClass(TokenUsageStore.UsageRecord.class);
        verify(usageStore).insert(captor.capture());
        assertThat(captor.getValue().priced()).isFalse();
        assertThat(captor.getValue().estimatedCost()).isNull();
        assertThat(captor.getValue().inputUnitPrice()).isNull();
        assertThat(captor.getValue().totalTokens()).isEqualTo(150L);
    }

    @Test
    void duplicateEventIsCountedAsDuplicateWithoutError() {
        when(pricingStore.mapByModel("tenant_001")).thenReturn(Map.of());
        when(usageStore.insert(any())).thenReturn(false);

        TokenUsageDtos.IngestResult result = service.reportForUser(principal(),
                new TokenUsageDtos.UsageBatchRequest(List.of(
                        new TokenUsageDtos.UsageEntry("auto_memory", null, null, null, null, null,
                                null, "s1", null, "a100", "m1", 1L, 1L, null, null, null,
                                "same-event", "2026-12-30T10:00:00"))));

        assertThat(result).isEqualTo(new TokenUsageDtos.IngestResult(1, 0, 1));
    }

    @Test
    void userReportRejectsInternalSourceAndNegativeTokens() {
        assertThatThrownBy(() -> service.reportForUser(principal(),
                new TokenUsageDtos.UsageBatchRequest(List.of(
                        new TokenUsageDtos.UsageEntry("gateway_task", null, null, null, null, null,
                                null, null, null, "a100", "m1", 1L, 1L, 0L, 0L, 0L, "e1", null)))))
                .isInstanceOf(TokenUsageException.class)
                .hasMessageContaining("仅支持 dsh_web 或 auto_memory");

        assertThatThrownBy(() -> service.reportForUser(principal(),
                new TokenUsageDtos.UsageBatchRequest(List.of(
                        new TokenUsageDtos.UsageEntry("dsh_web", null, null, null, null, null,
                                null, "s1", null, "a100", "m1", -1L, 1L, 0L, 0L, 0L, "e1", null)))))
                .isInstanceOf(TokenUsageException.class)
                .hasMessageContaining("不能为负数");

        verifyNoInteractions(usageStore, pricingStore);
    }

    @Test
    void internalIngestRecordsGatewayTaskAndMarksModelTestUnbillable() {
        when(pricingStore.mapByModel("tenant_001")).thenReturn(Map.of(
                TokenPricingStore.key("a100", "m1"), new TokenPricingStore.ModelPrice(
                        "a100", "m1",
                        new BigDecimal("1.000000"), new BigDecimal("2.000000"),
                        BigDecimal.ZERO, BigDecimal.ZERO,
                        "CNY", "usr_admin", null)));
        when(usageStore.insert(any())).thenReturn(true);

        TokenUsageDtos.IngestResult result = service.ingestInternal(new TokenUsageDtos.UsageBatchRequest(List.of(
                new TokenUsageDtos.UsageEntry(
                        "gateway_task", "tenant_001", "usr_1", "alice", "org_1", "project_001",
                        "task_1", "session_1", "analyst", "a100", "m1",
                        1000L, 500L, 0L, 0L, 100L, "gw-1", "2026-12-30T10:00:00"),
                new TokenUsageDtos.UsageEntry(
                        "model_test", "tenant_001", null, "system", null, null,
                        null, null, null, "a100", "m1",
                        100L, 1L, 0L, 0L, 0L, "test-1", "2026-12-30T10:00:01"))));

        assertThat(result).isEqualTo(new TokenUsageDtos.IngestResult(2, 2, 0));
        ArgumentCaptor<TokenUsageStore.UsageRecord> captor =
                ArgumentCaptor.forClass(TokenUsageStore.UsageRecord.class);
        verify(usageStore, org.mockito.Mockito.times(2)).insert(captor.capture());
        TokenUsageStore.UsageRecord gateway = captor.getAllValues().get(0);
        assertThat(gateway.source()).isEqualTo("gateway_task");
        assertThat(gateway.taskId()).isEqualTo("task_1");
        assertThat(gateway.agentProfile()).isEqualTo("analyst");
        assertThat(gateway.priced()).isTrue();
        assertThat(gateway.estimatedCost()).isEqualByComparingTo("0.00200000");
        TokenUsageStore.UsageRecord test = captor.getAllValues().get(1);
        assertThat(test.source()).isEqualTo("model_test");
        assertThat(test.billable()).isFalse();
        assertThat(test.priced()).isFalse();
        assertThat(test.estimatedCost()).isNull();
    }

    @Test
    void internalIngestRejectsUnknownSourceOrMissingTenant() {
        assertThatThrownBy(() -> service.ingestInternal(new TokenUsageDtos.UsageBatchRequest(List.of(
                new TokenUsageDtos.UsageEntry("unknown", "tenant_001", null, null, null, null,
                        null, null, null, "a100", "m1", 1L, 1L, 0L, 0L, 0L, "e1", null)))))
                .isInstanceOf(TokenUsageException.class)
                .hasMessageContaining("未知的用量来源");

        assertThatThrownBy(() -> service.ingestInternal(new TokenUsageDtos.UsageBatchRequest(List.of(
                new TokenUsageDtos.UsageEntry("gateway_task", "", null, null, null, null,
                        null, null, null, "a100", "m1", 1L, 1L, 0L, 0L, 0L, "e1", null)))))
                .isInstanceOf(TokenUsageException.class)
                .hasMessageContaining("缺少合法租户");
        verify(usageStore, never()).insert(any());
    }

    @Test
    void overviewParsesDateWindowFiltersAndGroupBy() {
        when(usageStore.summary(eq("tenant_001"), any())).thenReturn(new TokenUsageStore.Aggregate(
                2, 2, 1, 300, 100, 200, 0, 0, 10, new BigDecimal("1.23000000")));
        when(usageStore.groups(eq("tenant_001"), any(), eq("model"))).thenReturn(List.of(
                new TokenUsageStore.GroupRow("m1", "m1", new TokenUsageStore.Aggregate(
                        1, 1, 0, 300, 100, 200, 0, 0, 10, new BigDecimal("1.23000000")))));

        Map<String, Object> body = service.overview("tenant_001", new TokenUsageDtos.UsageQuery(
                "2026-12-01", "2026-12-02", "gateway_task", "usr_1", "org_1", "a100", "m1",
                "model", null, null));

        ArgumentCaptor<TokenUsageStore.QueryFilter> filterCaptor =
                ArgumentCaptor.forClass(TokenUsageStore.QueryFilter.class);
        verify(usageStore).summary(eq("tenant_001"), filterCaptor.capture());
        TokenUsageStore.QueryFilter filter = filterCaptor.getValue();
        assertThat(filter.from()).isEqualTo(LocalDateTime.of(2026, 12, 1, 0, 0));
        assertThat(filter.to()).isEqualTo(LocalDateTime.of(2026, 12, 3, 0, 0));
        assertThat(filter.source()).isEqualTo("gateway_task");
        assertThat(filter.userId()).isEqualTo("usr_1");
        assertThat(filter.orgId()).isEqualTo("org_1");
        assertThat(filter.providerId()).isEqualTo("a100");
        assertThat(filter.model()).isEqualTo("m1");
        assertThat(body).containsEntry("groupBy", "model").containsEntry("currency", "CNY");
        @SuppressWarnings("unchecked")
        Map<String, Object> summary = (Map<String, Object>) body.get("summary");
        assertThat(summary).containsEntry("calls", 2L).containsEntry("unpricedCalls", 1L)
                .containsEntry("totalTokens", 300L);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> groups = (List<Map<String, Object>>) body.get("groups");
        assertThat(groups).hasSize(1);
        assertThat(groups.get(0)).containsEntry("key", "m1").containsEntry("label", "m1");
    }

    @Test
    void overviewRejectsInvalidGroupAndRecordsRejectsBadPageSize() {
        assertThatThrownBy(() -> service.overview("tenant_001", new TokenUsageDtos.UsageQuery(
                null, null, null, null, null, null, null, "bad", null, null)))
                .isInstanceOf(TokenUsageException.class)
                .hasMessageContaining("groupBy");

        assertThatThrownBy(() -> service.records("tenant_001", new TokenUsageDtos.UsageQuery(
                null, null, null, null, null, null, null, null, 1, 201)))
                .isInstanceOf(TokenUsageException.class)
                .hasMessageContaining("size");
    }

    @Test
    void listPricesMergesProviderModelsWithConfiguredRows() {
        when(providerStore.list("tenant_001")).thenReturn(List.of(Map.of(
                "providerId", "a100",
                "displayName", "A100 本地",
                "models", List.of("m1", "m2"))));
        Map<String, TokenPricingStore.ModelPrice> prices = new LinkedHashMap<>();
        prices.put(TokenPricingStore.key("a100", "m1"), new TokenPricingStore.ModelPrice(
                "a100", "m1",
                new BigDecimal("2.000000"), new BigDecimal("8.000000"),
                BigDecimal.ZERO, BigDecimal.ZERO,
                "CNY", "usr_admin", "2026-12-30T10:00:00Z"));
        prices.put(TokenPricingStore.key("old", "m9"), new TokenPricingStore.ModelPrice(
                "old", "m9",
                new BigDecimal("1.000000"), new BigDecimal("2.000000"),
                BigDecimal.ZERO, BigDecimal.ZERO,
                "CNY", "usr_admin", "2026-12-30T10:00:00Z"));
        when(pricingStore.mapByModel("tenant_001")).thenReturn(prices);

        List<Map<String, Object>> items = service.listPrices("tenant_001");

        assertThat(items).hasSize(3);
        assertThat(items.get(0)).containsEntry("providerId", "a100")
                .containsEntry("modelName", "m1").containsEntry("configured", true);
        assertThat(items.get(1)).containsEntry("providerId", "a100")
                .containsEntry("modelName", "m2").containsEntry("configured", false);
        assertThat(items.get(2)).containsEntry("providerId", "old")
                .containsEntry("modelName", "m9").containsEntry("configured", true);
    }

    @Test
    void backendUsageUsesSystemAttributionAndBackendSource() {
        when(pricingStore.mapByModel("tenant_001")).thenReturn(Map.of());
        when(usageStore.insert(any())).thenReturn(true);

        service.recordBackendUsage("tenant_001", null, "a100", "m1",
                100L, 20L, 0L, 0L, 5L, "backend-1");

        ArgumentCaptor<TokenUsageStore.UsageRecord> captor =
                ArgumentCaptor.forClass(TokenUsageStore.UsageRecord.class);
        verify(usageStore).insert(captor.capture());
        assertThat(captor.getValue().source()).isEqualTo("backend_job");
        assertThat(captor.getValue().username()).isEqualTo("system");
        assertThat(captor.getValue().userId()).isNull();
        assertThat(captor.getValue().totalTokens()).isEqualTo(120L);
    }

    private static PilotUserPrincipal principal() {
        return new PilotUserPrincipal(
                "usr_1", "alice", "hash", "Alice",
                "tenant_001", "project_001", "ANALYST", true, (Instant) null,
                "org_1", "Org One", "Supplier");
    }
}
