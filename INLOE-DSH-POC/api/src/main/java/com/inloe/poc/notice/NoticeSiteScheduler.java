package com.inloe.poc.notice;

import java.time.LocalDateTime;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Component;

/**
 * 公开公示网站定时批量爬取调度：按 inloe_notice_site_schedule 单行配置轮询触发。
 * 通过 next_run_at 条件更新抢占触发权，多副本部署时只会有一个实例执行。
 */
@Component
@ConditionalOnProperty(prefix = "inloe.notice-site", name = "scheduler-enabled", havingValue = "true", matchIfMissing = false)
public class NoticeSiteScheduler {

    private static final Logger log = LoggerFactory.getLogger(NoticeSiteScheduler.class);

    private final NoticeSiteRepository repository;
    private final NoticeSiteCrawlService crawlService;
    private volatile boolean missingTableWarned;
    private volatile boolean badCronWarned;

    public NoticeSiteScheduler(NoticeSiteRepository repository, NoticeSiteCrawlService crawlService) {
        this.repository = repository;
        this.crawlService = crawlService;
    }

    @Scheduled(fixedDelayString = "${inloe.notice-site.scheduler-interval-ms:20000}",
            initialDelayString = "${inloe.notice-site.scheduler-initial-delay-ms:15000}")
    public void tick() {
        try {
            tickOnce();
            missingTableWarned = false;
        } catch (DataAccessException e) {
            if (!missingTableWarned) {
                missingTableWarned = true;
                log.warn("公开公示网站定时调度跳过：数据表尚未初始化（请执行 db/migrations/20261237_notice_sites.sql）");
            }
        } catch (RuntimeException e) {
            log.warn("公开公示网站定时调度检查失败: {}", e.toString());
        }
    }

    void tickOnce() {
        if (crawlService.activeBatchId() != null) {
            return;
        }
        Optional<NoticeSiteRepository.Schedule> scheduleOpt = repository.findSchedule();
        if (scheduleOpt.isEmpty()) {
            return;
        }
        NoticeSiteRepository.Schedule schedule = scheduleOpt.get();
        if (!schedule.enabled()) {
            return;
        }
        CronExpression cron;
        try {
            cron = MostNoticeCron.parse(schedule.cronExpression());
        } catch (IllegalArgumentException e) {
            if (!badCronWarned) {
                badCronWarned = true;
                log.warn("公开公示网站定时配置 cron 无效，已跳过: {}", e.getMessage());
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
            NoticeSiteCrawlService.BatchStart start = crawlService.startBatch(
                    NoticeSiteCrawlService.MODE_INCREMENTAL, NoticeSiteCrawlService.TRIGGER_SCHEDULE,
                    "scheduler", null);
            log.info("公开公示网站定时批量爬取已触发 batchId={} total={}", start.batchId(), start.total());
        } catch (BatchConflictException e) {
            log.info("公开公示网站定时爬取跳过：已有批量任务在运行 batchId={}", e.batchId());
        } catch (IllegalArgumentException e) {
            log.warn("公开公示网站定时爬取跳过：{}", e.getMessage());
        }
    }
}
