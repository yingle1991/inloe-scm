package com.inloe.poc.bid.flow;

import java.time.LocalDateTime;
import java.util.Map;

/** bid_eval_flow_template 记录：租户级轻量流程模板（员工启停、单步超时、评分项上限）。 */
public record BidEvalFlowTemplate(
        String templateId,
        String tenantId,
        String name,
        String description,
        Map<String, Object> config,
        String createdBy,
        String createdByName,
        String updatedBy,
        String updatedByName,
        LocalDateTime createdAt,
        LocalDateTime updatedAt) {
}
