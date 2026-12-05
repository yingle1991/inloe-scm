package com.inloe.poc.persistence;

import java.time.Instant;

/**
 * 已决审批（bid_review），用于网关不可达时展示审批结论。
 */
public record ReviewRecord(
        String reviewId,
        String reviewerId,
        String decision,
        String reason,
        Instant at) {
}
