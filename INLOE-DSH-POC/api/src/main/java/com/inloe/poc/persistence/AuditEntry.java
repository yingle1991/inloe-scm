package com.inloe.poc.persistence;

import java.time.Instant;
import java.util.Map;

public record AuditEntry(
        String auditId,
        String actor,
        String actorType,
        String action,
        String object,
        Map<String, Object> detail,
        Instant at) {
}
