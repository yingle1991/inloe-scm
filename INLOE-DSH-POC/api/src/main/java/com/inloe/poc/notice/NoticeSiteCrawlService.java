package com.inloe.poc.notice;

import jakarta.annotation.PostConstruct;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

/**
 * 公开公示网站多站点爬取服务：固定线程池并发抓取，站点/批量任务通过数据库运行记录驱动进度展示。
 * 同一站点同一时刻只允许一个任务；全局同一时刻只允许一个批量任务。
 */
@Service
public class NoticeSiteCrawlService {

    private static final Logger log = LoggerFactory.getLogger(NoticeSiteCrawlService.class);

    public static final String MODE_INCREMENTAL = "INCREMENTAL";
    public static final String MODE_FULL = "FULL";
    public static final String TRIGGER_MANUAL = "MANUAL";
    public static final String TRIGGER_SCHEDULE = "SCHEDULE";
    public static final String CHANNEL_MOST_KJJH = "MOST_KJJH";

    private final NoticeSiteRepository repository;
    private final NoticeSiteCrawler crawler;
    private final MostNoticeCrawler mostNoticeCrawler;
    private final NoticeArticleAiClassifier classifier;
    private final NoticeArticlePushService pushService;
    private final ExecutorService executor;
    private final ExecutorService batchCoordinator;
    private final Set<Long> activeSiteIds = ConcurrentHashMap.newKeySet();
    private final AtomicReference<String> activeBatchId = new AtomicReference<>();

    public NoticeSiteCrawlService(NoticeSiteRepository repository, NoticeSiteCrawler crawler,
            MostNoticeCrawler mostNoticeCrawler, NoticeSiteProperties props,
            NoticeArticleAiClassifier classifier, NoticeArticlePushService pushService) {
        this.repository = repository;
        this.crawler = crawler;
        this.mostNoticeCrawler = mostNoticeCrawler;
        this.classifier = classifier;
        this.pushService = pushService;
        AtomicInteger seq = new AtomicInteger();
        this.executor = Executors.newFixedThreadPool(props.workers(), r -> {
            Thread t = new Thread(r, "notice-site-crawler-" + seq.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
        this.batchCoordinator = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "notice-site-batch");
            t.setDaemon(true);
            return t;
        });
    }

    public record SingleStart(long runId, long siteId, String mode, String triggerType) {
    }

    public record BatchStart(String batchId, int total, String mode, String triggerType) {
    }

    private record RunTask(long runId, NoticeSiteRepository.Site site, LocalDate publishSince) {
    }

    @PostConstruct
    void recoverStaleRuns() {
        try {
            int n = repository.recoverStaleRuns();
            if (n > 0) {
                log.warn("公开公示网站：启动时发现 {} 条遗留 QUEUED/RUNNING 运行记录，已标记为失败", n);
            }
        } catch (DataAccessException e) {
            log.warn("公开公示网站数据表尚未初始化，跳过启动清理（请执行 db/migrations/20261237_notice_sites.sql）");
        }
    }

    public String activeBatchId() {
        return activeBatchId.get();
    }

    public boolean isSiteRunning(long siteId) {
        return activeSiteIds.contains(siteId);
    }

    public synchronized SingleStart startSite(NoticeSiteRepository.Site site, String mode, String operator) {
        return startSite(site, mode, operator, null);
    }

    public synchronized SingleStart startSite(NoticeSiteRepository.Site site, String mode, String operator,
            LocalDate publishSince) {
        String normalizedMode = normalizeMode(mode);
        if (activeSiteIds.contains(site.id())) {
            throw new SiteCrawlConflictException(site.id(), repository.findActiveRunId(site.id()).orElse(null));
        }
        long runId = repository.createRun(null, site.id(), TRIGGER_MANUAL, normalizedMode, operator, true);
        activeSiteIds.add(site.id());
        try {
            executor.submit(() -> {
                int changed = executeRun(runId, site, normalizedMode, publishSince);
                triggerAutoPush("SINGLE", "siteId=" + site.id() + " site=" + site.siteName()
                        + " runId=" + runId + " mode=" + normalizedMode, changed);
            });
        } catch (RuntimeException e) {
            activeSiteIds.remove(site.id());
            repository.finishRun(runId, "FAILED", 0, 0, 0, 0, 0, 0, "提交执行失败: " + e.getMessage());
            repository.updateSiteRuntime(site.id(), "FAILED", "提交执行失败: " + e.getMessage(), 0);
            throw e;
        }
        return new SingleStart(runId, site.id(), normalizedMode, TRIGGER_MANUAL);
    }

    public synchronized BatchStart startBatch(String mode, String triggerType, String operator,
            List<Long> requestedSiteIds) {
        return startBatch(mode, triggerType, operator, requestedSiteIds, null);
    }

    public synchronized BatchStart startBatch(String mode, String triggerType, String operator,
            List<Long> requestedSiteIds, LocalDate publishSince) {
        String normalizedMode = normalizeMode(mode);
        String runningBatch = activeBatchId.get();
        if (runningBatch != null) {
            throw new BatchConflictException(runningBatch);
        }
        List<NoticeSiteRepository.Site> candidates;
        if (requestedSiteIds != null && !requestedSiteIds.isEmpty()) {
            List<Long> distinct = new ArrayList<>(new LinkedHashSet<>(requestedSiteIds));
            candidates = repository.findSitesByIds(distinct);
            if (candidates.size() != distinct.size()) {
                Set<Long> foundIds = new LinkedHashSet<>();
                for (NoticeSiteRepository.Site s : candidates) {
                    foundIds.add(s.id());
                }
                List<Long> missing = distinct.stream().filter(id -> !foundIds.contains(id)).toList();
                throw new IllegalArgumentException("部分站点不存在：" + missing);
            }
        } else {
            candidates = repository.listEnabledSites();
        }
        List<NoticeSiteRepository.Site> targets = candidates.stream()
                .filter(s -> !activeSiteIds.contains(s.id()))
                .toList();
        if (targets.isEmpty()) {
            throw new IllegalArgumentException("没有可爬取的站点（请检查站点启用状态或是否正在爬取）");
        }
        String batchId = "B" + System.currentTimeMillis() + "-"
                + Integer.toHexString(ThreadLocalRandom.current().nextInt(0x10000));
        List<RunTask> tasks = new ArrayList<>();
        for (NoticeSiteRepository.Site site : targets) {
            activeSiteIds.add(site.id());
            long runId = repository.createRun(batchId, site.id(), triggerType, normalizedMode, operator, false);
            tasks.add(new RunTask(runId, site, publishSince));
        }
        activeBatchId.set(batchId);
        try {
            batchCoordinator.submit(() -> runBatch(batchId, tasks, normalizedMode));
        } catch (RuntimeException e) {
            activeBatchId.compareAndSet(batchId, null);
            for (RunTask task : tasks) {
                activeSiteIds.remove(task.site().id());
                repository.finishRun(task.runId(), "FAILED", 0, 0, 0, 0, 0, 0, "提交执行失败: " + e.getMessage());
                repository.updateSiteRuntime(task.site().id(), "FAILED", "提交执行失败: " + e.getMessage(), 0);
            }
            throw e;
        }
        return new BatchStart(batchId, tasks.size(), normalizedMode, triggerType);
    }

    private void runBatch(String batchId, List<RunTask> tasks, String mode) {
        try {
            List<CompletableFuture<Integer>> futures = new ArrayList<>();
            for (RunTask task : tasks) {
                futures.add(CompletableFuture.supplyAsync(
                        () -> executeRun(task.runId(), task.site(), mode, task.publishSince()), executor));
            }
            try {
                CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();
            } catch (CompletionException e) {
                log.warn("公开公示网站批量任务异常 batchId={}: {}", batchId, e.toString());
            }
            int changed = 0;
            for (CompletableFuture<Integer> future : futures) {
                try {
                    changed += future.join();
                } catch (RuntimeException e) {
                    log.warn("公开公示网站批量任务汇总变更数失败 batchId={}: {}", batchId, e.toString());
                }
            }
            log.info("公开公示网站批量爬取完成 batchId={} sites={} mode={} changedArticles={}",
                    batchId, tasks.size(), mode, changed);
            triggerAutoPush("BATCH", "batchId=" + batchId + " sites=" + tasks.size() + " mode=" + mode, changed);
        } finally {
            activeBatchId.compareAndSet(batchId, null);
        }
    }

    void triggerAutoPush(String source, String context, int changedArticles) {
        if (changedArticles <= 0) {
            log.info("公开公示资讯自动推送跳过 source={} context={} reason=本次抓取无新增或更新文章",
                    source, context);
            return;
        }
        try {
            boolean started = pushService.start(false, null, null, null, null, "AUTO_" + source);
            if (started) {
                log.info("公开公示资讯自动推送已触发 source={} context={} changedArticles={}",
                        source, context, changedArticles);
            } else {
                log.info("公开公示资讯自动推送跳过 source={} context={} changedArticles={} reason=已有推送任务在运行",
                        source, context, changedArticles);
            }
        } catch (RuntimeException e) {
            log.warn("公开公示资讯自动推送跳过 source={} context={} changedArticles={} reason={}",
                    source, context, changedArticles, e.getMessage());
        }
    }

    private int executeRun(long runId, NoticeSiteRepository.Site site, String mode, LocalDate publishSinceOverride) {
        Progress p = new Progress();
        String status = "SUCCEEDED";
        String error = null;
        int aiClassified = 0;
        LocalDate publishSince = resolvePublishSince(site.publishSince(), publishSinceOverride,
                LocalDate.now(MostNoticeCron.ZONE));
        try {
            repository.markRunStarted(runId);
            repository.markSiteRunning(site.id());
            crawlSite(site, mode, p, publishSince);
            if (p.listTotal == 0) {
                status = "FAILED";
                error = "列表页未识别到有效条目（已依次尝试静态解析、动态接口、内嵌数据、异步入口"
                        + (crawler.browserEnabled() ? "及浏览器渲染兜底" : "")
                        + "；可能为站点结构变化或访问受限）";
            } else {
                try {
                    aiClassified = classifier.classifyPendingForSite(site.id());
                } catch (RuntimeException e) {
                    log.warn("站点[{}]AI识别分类失败（不影响抓取结果）: {}", site.siteName(), e.getMessage());
                }
            }
            repository.finishRun(runId, status, p.pages, p.listTotal, p.inserted, p.updated,
                    p.detailFailed, p.external, error);
            repository.updateSiteRuntime(site.id(), status, error, p.inserted);
            log.info("公开公示网站抓取完成 siteId={} name={} runId={} status={} strategy={} list={} inserted={} updated={} duplicateSkipped={} detailFailed={} external={} publishSince={} aiClassified={}",
                    site.id(), site.siteName(), runId, status, p.listStrategy, p.listTotal, p.inserted,
                    p.updated, p.duplicatesSkipped, p.detailFailed, p.external, publishSince, aiClassified);
        } catch (Throwable t) {
            status = "FAILED";
            error = truncate(t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage(), 900);
            log.warn("公开公示网站抓取失败 siteId={} name={} runId={}: {}", site.id(), site.siteName(), runId, error);
            try {
                repository.finishRun(runId, status, p.pages, p.listTotal, p.inserted, p.updated,
                        p.detailFailed, p.external, error);
                repository.updateSiteRuntime(site.id(), status, error, p.inserted);
            } catch (RuntimeException e) {
                log.warn("公开公示网站：记录失败状态时出错 runId={}: {}", runId, e.toString());
            }
        } finally {
            activeSiteIds.remove(site.id());
        }
        return p.inserted + p.updated;
    }

    void crawlSite(NoticeSiteRepository.Site site, String mode, Progress p, LocalDate publishSince) {
        boolean full = MODE_FULL.equalsIgnoreCase(mode);
        if (CHANNEL_MOST_KJJH.equalsIgnoreCase(site.channelType())) {
            crawlMostKjjh(site, full, p, publishSince);
        } else {
            crawlGeneric(site, full, p, publishSince);
        }
    }

    /**
     * 默认只保留最近一次 10 月 1 日之后发布的公告；跨年后仍取上一年的 10 月 1 日，避免年初误抓空。
     */
    static LocalDate resolvePublishSince(LocalDate sitePublishSince, LocalDate requestOverride, LocalDate today) {
        if (requestOverride != null) {
            return requestOverride;
        }
        if (sitePublishSince != null) {
            return sitePublishSince;
        }
        LocalDate thisYear = LocalDate.of(today.getYear(), 10, 1);
        return today.isBefore(thisYear) ? thisYear.minusYears(1) : thisYear;
    }

    public static LocalDate effectivePublishSince(NoticeSiteRepository.Site site) {
        return resolvePublishSince(site.publishSince(), null, LocalDate.now(MostNoticeCron.ZONE));
    }

    static boolean beforePublishSince(LocalDate publishDate, LocalDate publishSince) {
        return publishDate != null && publishSince != null && publishDate.isBefore(publishSince);
    }

    private void crawlMostKjjh(NoticeSiteRepository.Site site, boolean full, Progress p, LocalDate publishSince) {
        String firstHtml = mostNoticeCrawler.fetch(mostNoticeCrawler.listUrl(1));
        MostNoticeCrawler.ListPage firstPage = mostNoticeCrawler.parseList(firstHtml);
        int totalPages = firstPage.totalPages() == null ? 1 : Math.max(1, Math.min(firstPage.totalPages(), 200));
        int pruned = repository.pruneArticlesBefore(site.id(), publishSince);
        if (pruned > 0) {
            log.info("站点[{}]清理早于 {} 的历史内容 {} 条", site.siteName(), publishSince, pruned);
        }
        for (int page = 1; page <= totalPages; page++) {
            MostNoticeCrawler.ListPage listPage = firstPage;
            if (page > 1) {
                String listHtml;
                try {
                    crawler.sleepDelay();
                    listHtml = mostNoticeCrawler.fetch(mostNoticeCrawler.listUrl(page));
                } catch (RuntimeException e) {
                    log.warn("科技部通道第 {} 页列表获取失败，跳过: {}", page, e.getMessage());
                    continue;
                }
                listPage = mostNoticeCrawler.parseList(listHtml);
            }
            p.pages++;
            for (MostNoticeCrawler.ListItem item : listPage.items()) {
                if (item.path() == null || item.path().isBlank()) {
                    continue;
                }
                p.listTotal++;
                String url = mostNoticeCrawler.resolveUrl(item.path());
                if (url.length() > 760) {
                    url = url.substring(0, 760);
                }
                LocalDate listDate = MostNoticeCrawler.parseDate(item.date());
                if (beforePublishSince(listDate, publishSince)) {
                    continue;
                }
                String region = NoticeRegionResolver.resolve(site.region(), url);
                boolean exists = repository.existsArticle(site.id(), url);
                if (mostNoticeCrawler.isExternal(url) || NoticeSiteCrawler.isAttachmentUrl(url)) {
                    p.external++;
                    if (exists) {
                        repository.updateArticleMeta(site.id(), url, item.title(), listDate, item.unit(), region);
                        p.updated++;
                    } else {
                        insertArticleIfNotDuplicate(site, url, safe(item.title()), listDate, safe(item.unit()),
                                "", true, region, p);
                    }
                    continue;
                }
                if (exists && !full) {
                    repository.updateArticleMeta(site.id(), url, item.title(), listDate, item.unit(), region);
                    p.updated++;
                    continue;
                }
                try {
                    crawler.sleepDelay();
                    String detailHtml = mostNoticeCrawler.fetch(url);
                    MostNoticeCrawler.Detail detail = mostNoticeCrawler.parseDetail(detailHtml);
                    String title = detail.title().isBlank() ? safe(item.title()) : detail.title();
                    LocalDate publishDate = MostNoticeCrawler.parseDate(detail.publishDate());
                    if (publishDate == null) {
                        publishDate = listDate;
                    }
                    if (beforePublishSince(publishDate, publishSince)) {
                        continue;
                    }
                    String source = detail.source().isBlank() ? safe(item.unit()) : detail.source();
                    String content = detail.content() == null ? "" : detail.content();
                    if (exists) {
                        repository.upsertArticle(site.id(), url, title, publishDate, source,
                                content, false, region);
                        p.updated++;
                    } else {
                        insertArticleIfNotDuplicate(site, url, title, publishDate, source,
                                content, false, region, p);
                    }
                } catch (RuntimeException e) {
                    p.detailFailed++;
                    log.warn("科技部通道详情抓取失败 {} -> {}", url, e.getMessage());
                    if (exists) {
                        repository.updateArticleMeta(site.id(), url, item.title(), listDate, item.unit(), region);
                        p.updated++;
                    } else {
                        insertArticleIfNotDuplicate(site, url, safe(item.title()), listDate, safe(item.unit()),
                                "", false, region, p);
                    }
                }
            }
        }
    }

    private void crawlGeneric(NoticeSiteRepository.Site site, boolean full, Progress p, LocalDate publishSince) {
        NoticeSiteCrawler.Fetched list = crawler.fetch(site.crawlUrl());
        int maxItems = Math.max(1, Math.min(site.maxItems(), 50));
        ListExtraction extraction = extractList(list, maxItems, site.siteName());
        if (extraction.items().isEmpty() && crawler.browserEnabled() && !list.rendered()) {
            try {
                NoticeSiteCrawler.Fetched rendered = crawler.fetchRendered(site.crawlUrl());
                ListExtraction browserExtraction = extractList(rendered, maxItems, site.siteName());
                if (!browserExtraction.items().isEmpty()) {
                    list = rendered;
                    String strategy = browserExtraction.strategy().startsWith("BROWSER_")
                            ? browserExtraction.strategy()
                            : "BROWSER_" + browserExtraction.strategy();
                    extraction = new ListExtraction(browserExtraction.items(), strategy);
                } else {
                    log.warn("站点[{}]浏览器渲染后仍未识别到列表条目", site.siteName());
                }
            } catch (RuntimeException e) {
                log.warn("站点[{}]浏览器渲染兜底失败: {}", site.siteName(), e.getMessage());
            }
        }
        List<NoticeSiteCrawler.ListItem> items = extraction.items();
        p.pages = 1;
        p.listTotal = items.size();
        p.listStrategy = extraction.strategy();
        if (items.isEmpty()) {
            return;
        }
        int pruned = repository.pruneArticlesBefore(site.id(), publishSince);
        if (pruned > 0) {
            log.info("站点[{}]清理早于 {} 的历史内容 {} 条", site.siteName(), publishSince, pruned);
        }
        for (NoticeSiteCrawler.ListItem item : items) {
            String url = item.url();
            if (url == null || url.isBlank()) {
                continue;
            }
            if (beforePublishSince(item.date(), publishSince)) {
                continue;
            }
            String region = NoticeRegionResolver.resolve(site.region(), url);
            boolean exists = repository.existsArticle(site.id(), url);
            if (NoticeSiteCrawler.isExternal(list.finalUrl(), url) || NoticeSiteCrawler.isAttachmentUrl(url)) {
                p.external++;
                if (exists) {
                    repository.updateArticleMeta(site.id(), url, item.title(), item.date(),
                            site.institution(), region);
                    p.updated++;
                } else {
                    insertArticleIfNotDuplicate(site, url, safe(item.title()), item.date(),
                            safe(site.institution()), "", true, region, p);
                }
                continue;
            }
            if (exists && !full) {
                repository.updateArticleMeta(site.id(), url, item.title(), item.date(),
                        site.institution(), region);
                p.updated++;
                continue;
            }
            try {
                crawler.sleepDelay();
                NoticeSiteCrawler.Fetched detailFetched = crawler.fetch(url, 1);
                NoticeSiteCrawler.Detail detail = crawler.parseDetail(detailFetched.html(), item.title());
                String title = detail.title().isBlank() ? safe(item.title()) : detail.title();
                LocalDate publishDate = detail.publishDate() != null ? detail.publishDate() : item.date();
                if (beforePublishSince(publishDate, publishSince)) {
                    continue;
                }
                String source = detail.source().isBlank() ? safe(site.institution()) : detail.source();
                String content = detail.content() == null ? "" : detail.content();
                if (exists) {
                    repository.upsertArticle(site.id(), url, title, publishDate, source,
                            content, false, region);
                    p.updated++;
                } else {
                    insertArticleIfNotDuplicate(site, url, title, publishDate, source,
                            content, false, region, p);
                }
            } catch (RuntimeException e) {
                p.detailFailed++;
                log.warn("站点[{}]详情抓取失败 {} -> {}", site.siteName(), url, e.getMessage());
                if (exists) {
                    repository.updateArticleMeta(site.id(), url, item.title(), item.date(),
                            site.institution(), region);
                    p.updated++;
                } else {
                    insertArticleIfNotDuplicate(site, url, safe(item.title()), item.date(),
                            safe(site.institution()), "", false, region, p);
                }
            }
        }
    }

    private void insertArticleIfNotDuplicate(NoticeSiteRepository.Site site, String url, String title,
            LocalDate publishDate, String source, String content, boolean external, String region, Progress p) {
        if (repository.insertArticleIfNotDuplicate(site.id(), url, title, publishDate, source, content,
                external, region)) {
            p.inserted++;
        } else {
            p.duplicatesSkipped++;
            log.debug("站点[{}]跳过重复文章（相同链接且相同标题已存在于启用站点）: {}", site.siteName(), url);
        }
    }

    private record ListExtraction(List<NoticeSiteCrawler.ListItem> items, String strategy) {
    }

    /**
     * 列表抽取步骤编排：每一步都校验“非空列表”，为空才进入下一步；浏览器页面会带 BROWSER_ 前缀。
     */
    private ListExtraction extractList(NoticeSiteCrawler.Fetched page, int maxItems, String siteName) {
        String prefix = page.rendered() ? "BROWSER_" : "";
        List<NoticeSiteCrawler.ListItem> items = crawler.parseList(page.html(), page.finalUrl(), maxItems);
        List<NoticeSiteCrawler.ListItem> best = items;
        String bestStrategy = items.isEmpty() ? "NONE" : prefix + "STATIC_LIST";
        if (items.size() < 2) {
            List<NoticeSiteCrawler.ListItem> dynamic = crawler.parseDynamicList(page.html(), page.finalUrl(), maxItems);
            if (dynamic.size() > best.size()) {
                best = dynamic;
                bestStrategy = prefix + "DYNAMIC_API";
            }
            if (best.size() < 2) {
                List<NoticeSiteCrawler.ListItem> embedded =
                        crawler.parseEmbeddedList(page.html(), page.finalUrl(), maxItems);
                if (embedded.size() > best.size()) {
                    best = embedded;
                    bestStrategy = prefix + "EMBEDDED_JSON";
                }
            }
            if (best.size() < 2) {
                String deferred = crawler.resolveDeferredListUrl(page.html(), page.finalUrl());
                if (deferred != null) {
                    try {
                        NoticeSiteCrawler.Fetched inner = crawler.fetch(deferred);
                        List<NoticeSiteCrawler.ListItem> innerItems =
                                crawler.parseList(inner.html(), inner.finalUrl(), maxItems);
                        String innerStrategy = "DEFERRED_STATIC_LIST";
                        if (innerItems.isEmpty()) {
                            innerItems = crawler.parseDynamicList(inner.html(), inner.finalUrl(), maxItems);
                            innerStrategy = "DEFERRED_DYNAMIC_API";
                        }
                        if (innerItems.isEmpty()) {
                            innerItems = crawler.parseEmbeddedList(inner.html(), inner.finalUrl(), maxItems);
                            innerStrategy = "DEFERRED_EMBEDDED_JSON";
                        }
                        if (innerItems.size() > best.size()) {
                            best = innerItems;
                            bestStrategy = (inner.rendered() ? "BROWSER_" : "") + innerStrategy;
                        }
                    } catch (RuntimeException e) {
                        log.warn("公开公示网站：栏目异步入口页获取失败 {} -> {}: {}", siteName, deferred, e.getMessage());
                    }
                }
            }
        }
        return new ListExtraction(best, bestStrategy);
    }

    private static String normalizeMode(String mode) {
        return MODE_FULL.equalsIgnoreCase(mode) ? MODE_FULL : MODE_INCREMENTAL;
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }

    private static String truncate(String text, int max) {
        if (text == null) {
            return null;
        }
        return text.length() <= max ? text : text.substring(0, max);
    }

    static final class Progress {
        int pages;
        int listTotal;
        int inserted;
        int updated;
        int duplicatesSkipped;
        int detailFailed;
        int external;
        String listStrategy;
    }
}
