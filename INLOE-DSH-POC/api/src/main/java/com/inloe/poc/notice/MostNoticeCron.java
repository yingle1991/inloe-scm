package com.inloe.poc.notice;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import org.springframework.scheduling.support.CronExpression;

/** 定时爬取 Cron 计算工具：使用 Asia/Shanghai 本地时间，Spring 6 位 Cron（秒 分 时 日 月 周）。 */
public final class MostNoticeCron {

    public static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    public static final String DEFAULT_CRON = "0 0 8 * * *";

    private MostNoticeCron() {
    }

    public static LocalDateTime now() {
        return LocalDateTime.now(ZONE);
    }

    public static CronExpression parse(String expression) {
        if (expression == null || expression.isBlank()) {
            throw new IllegalArgumentException("cron 表达式不能为空（需 6 位：秒 分 时 日 月 周）");
        }
        String trimmed = expression.trim();
        int parts = trimmed.split("\\s+").length;
        if (parts != 6) {
            throw new IllegalArgumentException("cron 表达式需为 6 位（秒 分 时 日 月 周），当前 " + parts + " 位");
        }
        try {
            return CronExpression.parse(trimmed);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("cron 表达式无效: " + e.getMessage());
        }
    }

    public static LocalDateTime next(CronExpression cron, LocalDateTime after) {
        ZonedDateTime base = after.atZone(ZONE);
        ZonedDateTime next = cron.next(base);
        return next == null ? null : next.toLocalDateTime();
    }

    public static LocalDateTime next(String expression, LocalDateTime after) {
        return next(parse(expression), after);
    }
}
