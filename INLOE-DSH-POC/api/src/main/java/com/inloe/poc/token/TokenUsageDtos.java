package com.inloe.poc.token;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;

/** Token 计费统计的请求/响应模型。 */
public final class TokenUsageDtos {

    private TokenUsageDtos() {
    }

    public record UsageEntry(
            String source,
            String tenantId,
            String userId,
            String username,
            String orgId,
            String projectId,
            String taskId,
            String sessionId,
            String agentProfile,
            String providerId,
            String model,
            Long inputTokens,
            Long outputTokens,
            Long cacheReadTokens,
            Long cacheWriteTokens,
            Long reasoningTokens,
            String eventKey,
            String occurredAt) {
    }

    public record UsageBatchRequest(List<UsageEntry> items) {
    }

    public record IngestResult(int received, int inserted, int duplicates) {
    }

    public record PriceItem(
            @NotBlank @Size(max = 32) String providerId,
            @NotBlank @Size(max = 128) String modelName,
            @DecimalMin("0") BigDecimal inputPricePerMillion,
            @DecimalMin("0") BigDecimal outputPricePerMillion,
            @DecimalMin("0") BigDecimal cacheReadPricePerMillion,
            @DecimalMin("0") BigDecimal cacheWritePricePerMillion,
            @Size(max = 8) String currency) {
    }

    public record PriceBatchRequest(List<@Valid PriceItem> items) {
    }

    public record UsageQuery(
            String from,
            String to,
            String source,
            String userId,
            String orgId,
            String providerId,
            String model,
            String groupBy,
            Integer page,
            Integer size) {
    }
}
