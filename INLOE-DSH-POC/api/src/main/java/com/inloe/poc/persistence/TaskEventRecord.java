package com.inloe.poc.persistence;

import java.time.Instant;
import java.util.Map;

/**
 * 已落库的任务事件（不含模型思维链）。
 */
public record TaskEventRecord(
        String eventId,
        int seq,
        String type,
        Map<String, Object> payload,
        Instant at) {
}
