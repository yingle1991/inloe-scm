package com.inloe.poc.notice;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * 对相同工具、相同参数的短时重复调用做熔断，避免客户端 Agent 卡在无效重试循环里持续打库。
 */
public final class NoticeMcpCallGuard {

    public record Decision(boolean allowed, int repeatedCount, long retryAfterSeconds) {
    }

    private static final class Window {
        long firstSeen;
        long lastSeen;
        long blockedUntil;
        int count;
    }

    private final int maxAllowedCalls;
    private final long windowMillis;
    private final long blockMillis;
    private final LongSupplier clock;
    private final Map<String, Window> windows = new HashMap<>();

    public NoticeMcpCallGuard(int maxAllowedCalls, long windowMillis, long blockMillis) {
        this(maxAllowedCalls, windowMillis, blockMillis, System::currentTimeMillis);
    }

    NoticeMcpCallGuard(int maxAllowedCalls, long windowMillis, long blockMillis, LongSupplier clock) {
        if (maxAllowedCalls < 1) {
            throw new IllegalArgumentException("maxAllowedCalls must be >= 1");
        }
        if (windowMillis < 1 || blockMillis < 1) {
            throw new IllegalArgumentException("windowMillis and blockMillis must be >= 1");
        }
        this.maxAllowedCalls = maxAllowedCalls;
        this.windowMillis = windowMillis;
        this.blockMillis = blockMillis;
        this.clock = clock;
    }

    public synchronized Decision check(String toolName, String argumentsJson) {
        long now = clock.getAsLong();
        prune(now);
        String key = toolName + '\n' + sha256(argumentsJson == null ? "" : argumentsJson);
        Window window = windows.get(key);
        if (window == null) {
            window = new Window();
            window.firstSeen = now;
            window.count = 1;
            window.lastSeen = now;
            windows.put(key, window);
            return new Decision(true, 1, 0);
        }
        if (window.blockedUntil > now) {
            window.lastSeen = now;
            return new Decision(false, window.count, seconds(window.blockedUntil - now));
        }
        if (window.blockedUntil > 0) {
            window.firstSeen = now;
            window.count = 1;
            window.lastSeen = now;
            window.blockedUntil = 0;
            return new Decision(true, 1, 0);
        }
        if (now - window.firstSeen <= windowMillis) {
            window.count++;
        } else {
            window.firstSeen = now;
            window.count = 1;
        }
        window.lastSeen = now;
        if (window.count > maxAllowedCalls) {
            window.blockedUntil = now + blockMillis;
            return new Decision(false, window.count, seconds(blockMillis));
        }
        return new Decision(true, window.count, 0);
    }

    private void prune(long now) {
        long keepMillis = windowMillis + blockMillis + 60_000L;
        windows.values().removeIf(w -> now - w.lastSeen > keepMillis && w.blockedUntil <= now);
    }

    private static long seconds(long millis) {
        return Math.max(1L, (millis + 999L) / 1000L);
    }

    private static String sha256(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
