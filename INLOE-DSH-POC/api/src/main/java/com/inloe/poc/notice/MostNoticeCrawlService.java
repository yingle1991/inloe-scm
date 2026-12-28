package com.inloe.poc.notice;

import jakarta.annotation.PostConstruct;
import java.time.LocalDate;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

/**
 * 科技部通知公告爬取执行服务：单线程异步执行，同一时刻只允许一个爬取任务。
 * INCREMENTAL 只抓新链接（已存在的只刷新列表元信息）；FULL 刷新全部条目的标题/日期/来源/正文。
 */
@Service
public class MostNoticeCrawlService {

    private static final Logger log = LoggerFactory.getLogger(MostNoticeCrawlService.class);

    public static final String MODE_INCREMENTAL = "INCREMENTAL";
    public static final String MODE_FULL = "FULL";
    public static final String TRIGGER_MANUAL = "MANUAL";
    public static final String TRIGGER_SCHEDULE = "SCHEDULE";

    private final MostNoticeCrawler crawler;
    private final MostNoticeRepository repository;
    private final ExecutorService executor;
    private final AtomicReference<Long> runningRunId = new AtomicReference<>();

    public MostNoticeCrawlService(MostNoticeCrawler crawler, MostNoticeRepository repository) {
        this.crawler = crawler;
        this.repository = repository;
        this.executor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "most-notice-crawler");
            t.setDaemon(true);
            return t;
        });
    }

    public record CrawlStart(long runId, String mode, String triggerType) {
    }

    public record CrawlOutcome(
            int pagesTotal,
            int listTotal,
            int inserted,
            int updated,
            int detailFailed,
            int externalCount) {
    }

    @PostConstruct
    void recoverStaleRuns() {
        try {
            int n = repository.failStaleRuns();
            if (n > 0) {
                log.warn("通知公告：启动时发现 {} 条遗留 RUNNING 运行记录，已标记为失败", n);
            }
        } catch (DataAccessException e) {
            log.warn("通知公告数据表尚未初始化，跳过启动清理（请执行 db/migrations/20261236_most_notice.sql）");
        }
    }

    public boolean isRunning() {
        return runningRunId.get() != null;
    }

    public Long runningRunId() {
        return runningRunId.get();
    }

    public synchronized CrawlStart start(String mode, String triggerType, String operator) {
        String normalizedMode = MODE_FULL.equalsIgnoreCase(mode) ? MODE_FULL : MODE_INCREMENTAL;
        if (isRunning()) {
            throw new CrawlConflictException(runningRunId.get());
        }
        long runId = repository.createRun(triggerType, normalizedMode, operator);
        runningRunId.set(runId);
        try {
            executor.submit(() -> execute(runId, normalizedMode));
        } catch (RuntimeException e) {
            runningRunId.compareAndSet(runId, null);
            repository.finishRun(runId, "FAILED", 0, 0, 0, 0, 0, 0, "提交执行失败: " + e.getMessage());
            throw e;
        }
        return new CrawlStart(runId, normalizedMode, triggerType);
    }

    private void execute(long runId, String mode) {
        Progress progress = new Progress();
        try {
            crawl(mode, progress);
            repository.finishRun(runId, "SUCCEEDED", progress.pages, progress.listTotal, progress.inserted,
                    progress.updated, progress.detailFailed, progress.external, null);
            log.info("通知公告爬取完成 runId={} mode={} pages={} list={} inserted={} updated={} detailFailed={} external={}",
                    runId, mode, progress.pages, progress.listTotal, progress.inserted, progress.updated,
                    progress.detailFailed, progress.external);
        } catch (Throwable t) {
            log.warn("通知公告爬取失败 runId={} mode={}: {}", runId, mode, t.toString());
            String message = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
            if (message.length() > 900) {
                message = message.substring(0, 900);
            }
            try {
                repository.finishRun(runId, "FAILED", progress.pages, progress.listTotal, progress.inserted,
                        progress.updated, progress.detailFailed, progress.external, message);
            } catch (RuntimeException e) {
                log.warn("通知公告：记录失败状态时出错 runId={}: {}", runId, e.toString());
            }
        } finally {
            runningRunId.compareAndSet(runId, null);
        }
    }

    /** 同步执行一次完整爬取（供后台线程调用，包内可见便于测试）。 */
    CrawlOutcome crawl(String mode, Progress progress) {
        boolean full = MODE_FULL.equalsIgnoreCase(mode);
        String firstHtml = crawler.fetch(crawler.listUrl(1));
        MostNoticeCrawler.ListPage firstPage = crawler.parseList(firstHtml);
        int totalPages = firstPage.totalPages() == null ? 1 : Math.max(1, Math.min(firstPage.totalPages(), 200));
        for (int page = 1; page <= totalPages; page++) {
            MostNoticeCrawler.ListPage listPage = firstPage;
            if (page > 1) {
                String listHtml;
                try {
                    crawler.sleepDelay();
                    listHtml = crawler.fetch(crawler.listUrl(page));
                } catch (RuntimeException e) {
                    log.warn("通知公告第 {} 页列表获取失败，跳过: {}", page, e.getMessage());
                    continue;
                }
                listPage = crawler.parseList(listHtml);
            }
            progress.pages++;
            for (MostNoticeCrawler.ListItem item : listPage.items()) {
                if (item.path() == null || item.path().isBlank()) {
                    continue;
                }
                progress.listTotal++;
                String url = crawler.resolveUrl(item.path());
                LocalDate listDate = MostNoticeCrawler.parseDate(item.date());
                boolean exists = repository.existsByUrl(url);
                if (crawler.isExternal(url)) {
                    progress.external++;
                    if (exists) {
                        repository.refreshMetadata(url, item.title(), listDate, item.unit());
                        progress.updated++;
                    } else {
                        repository.upsertFull(url, safe(item.title()), listDate, safe(item.unit()), "", true);
                        progress.inserted++;
                    }
                    continue;
                }
                if (exists && !full) {
                    repository.refreshMetadata(url, item.title(), listDate, item.unit());
                    progress.updated++;
                    continue;
                }
                String detailHtml;
                try {
                    crawler.sleepDelay();
                    detailHtml = crawler.fetch(url);
                } catch (RuntimeException e) {
                    progress.detailFailed++;
                    log.warn("通知公告详情抓取失败 {} -> {}", url, e.getMessage());
                    continue;
                }
                MostNoticeCrawler.Detail detail = crawler.parseDetail(detailHtml);
                String title = detail.title().isBlank() ? safe(item.title()) : detail.title();
                LocalDate publishDate = MostNoticeCrawler.parseDate(detail.publishDate());
                if (publishDate == null) {
                    publishDate = listDate;
                }
                String source = detail.source().isBlank() ? safe(item.unit()) : detail.source();
                repository.upsertFull(url, title, publishDate, source, detail.content() == null ? "" : detail.content(), false);
                if (exists) {
                    progress.updated++;
                } else {
                    progress.inserted++;
                }
            }
        }
        return progress.toOutcome();
    }

    /** 手工触发时 run 已提前创建；此处只同步执行主体。 */
    CrawlOutcome crawlOnce(String mode) {
        Progress progress = new Progress();
        crawl(mode, progress);
        return progress.toOutcome();
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }

    static final class Progress {
        int pages;
        int listTotal;
        int inserted;
        int updated;
        int detailFailed;
        int external;

        CrawlOutcome toOutcome() {
            return new CrawlOutcome(pages, listTotal, inserted, updated, detailFailed, external);
        }
    }
}
