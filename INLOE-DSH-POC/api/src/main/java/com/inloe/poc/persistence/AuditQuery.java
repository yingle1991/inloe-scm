package com.inloe.poc.persistence;

import java.time.LocalDate;

public record AuditQuery(
        String tenantId,
        String actor,
        String action,
        String object,
        LocalDate from,
        LocalDate to,
        int page,
        int size) {

    public int offset() {
        return (page - 1) * size;
    }
}
