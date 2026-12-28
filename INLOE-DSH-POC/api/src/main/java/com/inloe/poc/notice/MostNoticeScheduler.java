package com.inloe.poc.notice;

import java.time.LocalDateTime;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Component;

/**
 * 通知公告定时爬取调度：按 inloe_most_notice_schedule 单行配置轮询触发。
 * 通过 next_run_at 条件更新抢占触发权，多副本部署时只会有一个实例执行。
 */
@Component
public class MostNoticeScheduler {

    private static final Logger log = LoggerFactory.getLogger(MostNoticeScheduler.class);

    private final MostNoticeRepository repository;
    private final MostNoticeCrawlService crawlService;
    private volatile boolean missingTableWarned;
    private volatile boolean badCronWarned;

    public MostNoticeScheduler(MostNoticeRepository repository, MostNoticeCrawlService crawlService) {
        this.repository = repository;
        this.crawlService = crawlService;
    }

    @Scheduled(fixedDelayString = "${inloe.most-notice.scheduler-interval-ms:20000}",
            initialDelayString = "${inloe.most-notice.scheduler-initial-delay-ms:15000}")
    public void tick() {
        try {
            tickOnce();
            missingTableWarned = false;
        } catch (DataAccessException e) {
            if (!missingTableWarned) {
                missingTableWarned = true;
                log.warn("通知公告定时调度跳过：数据表尚未初始化（请执行 db/migrations/20261236_most_notice.sql）");
            }
        } catch (RuntimeException e) {
            log.warn("通知公告定时调度检查失败: {}", e.toString());
        }
    }

    void tickOnce() {
        if (crawlService.isRunning()) {
            return;
        }
        Optional<MostNoticeRepository.Schedule> scheduleOpt = repository.findSchedule();
        if (scheduleOpt.isEmpty()) {
            return;
        }
        MostNoticeRepository.Schedule schedule = scheduleOpt.get();
        if (!schedule.enabled()) {
            return;
        }
        CronExpression cron;
        try {
            cron = MostNoticeCron.parse(schedule.cronExpression());
        } catch (IllegalArgumentException e) {
            if (!badCronWarned) {
                badCronWarned = true;
                log.warn("通知公告定时配置 cron 无效，已跳过: {}", e.getMessage());
            }
            return;
        }
        badCronWarned = false;
        LocalDateTime now = MostNoticeCron.now();
        LocalDateTime nextRunAt = schedule.nextRunAt();
        if (nextRunAt == null) {
            repository.updateNextRun(MostNoticeCron.next(cron, now));
            return;
        }
        if (nextRunAt.isAfter(now)) {
            return;
        }
        LocalDateTime following = MostNoticeCron.next(cron, now);
        if (!repository.claimSchedule(nextRunAt, following)) {
            return;
        }
        try {
            MostNoticeCrawlService.CrawlStart start = crawlService.start(
                    MostNoticeCrawlService.MODE_INCREMENTAL, MostNoticeCrawlService.TRIGGER_SCHEDULE, "scheduler");
            log.info("通知公告定时爬取已触发 runId={}", start.runId());
        } catch (CrawlConflictException e) {
            log.info("通知公告定时爬取跳过：已有任务在运行 runId={}", e.runId());
        }
    }
}
