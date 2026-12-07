package com.inloe.poc.ask;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * 问数限流：按用户滑动窗口计数。POC 单实例够用；多副本需改共享存储。
 */
@Component
public class AskRateLimiter {

    private static final long WINDOW_MS = 10L * 60 * 1000;

    private final Map<String, Deque<Long>> hits = new ConcurrentHashMap<>();
    private final int limit;

    public AskRateLimiter(AskProperties properties) {
        this.limit = Math.max(1, properties.questionsPer10Minutes());
    }

    public boolean allow(String key) {
        long now = System.currentTimeMillis();
        Deque<Long> window = hits.computeIfAbsent(key, ignored -> new ArrayDeque<>());
        synchronized (window) {
            while (!window.isEmpty() && now - window.peekFirst() >= WINDOW_MS) {
                window.pollFirst();
            }
            if (window.size() >= limit) {
                return false;
            }
            window.addLast(now);
            return true;
        }
    }
}
