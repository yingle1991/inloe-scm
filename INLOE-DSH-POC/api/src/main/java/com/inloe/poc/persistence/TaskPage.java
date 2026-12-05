package com.inloe.poc.persistence;

import java.util.List;

public record TaskPage(
        List<TaskSummary> items,
        int page,
        int size,
        long total,
        boolean hasMore) {
}
