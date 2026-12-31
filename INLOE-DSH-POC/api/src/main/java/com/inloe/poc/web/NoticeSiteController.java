package com.inloe.poc.web;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.notice.BatchConflictException;
import com.inloe.poc.notice.MostNoticeCrawler;
import com.inloe.poc.notice.MostNoticeCron;
import com.inloe.poc.notice.NoticeArticleAiClassifier;
import com.inloe.poc.notice.NoticeArticlePushService;
import com.inloe.poc.notice.NoticeSiteCrawlService;
import com.inloe.poc.notice.NoticeSiteRepository;
import com.inloe.poc.notice.SiteCrawlConflictException;
import com.inloe.poc.persistence.TaskPersistence;
import java.net.URI;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 公开公示网站爬虫维护界面接口：站点清单/启停/抓取地址维护、单站/批量爬取、执行记录、
 * 抓取内容浏览与定时配置。浏览类接口登录用户可读，写操作仅管理员并记录审计。
 */
@RestController
@RequestMapping("/api/notice-sites")
public class NoticeSiteController {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final String DEFAULT_CRON = "0 30 8 * * *";
    private static final String SCHEDULE_OBJECT = "inloe_notice_site_schedule";
    private static final String PUSH_TARGET_OBJECT = "inloe_notice_push_target";
    private static final String DEFAULT_PUSH_TARGET_NAME = "默认推送目标";
    private static final String CHANNEL_GENERIC = "GENERIC";
    private static final String CHANNEL_MOST = "MOST_KJJH";
    private static final List<String> RUN_STATUSES = List.of("QUEUED", "RUNNING", "SUCCEEDED", "FAILED");
    private static final List<String> SITE_STATUSES = List.of("NEVER", "RUNNING", "SUCCEEDED", "FAILED");

    private final NoticeSiteRepository repository;
    private final NoticeSiteCrawlService crawlService;
    private final NoticeArticleAiClassifier classifier;
    private final NoticeArticlePushService pushService;
    private final TaskPersistence persistence;

    public NoticeSiteController(NoticeSiteRepository repository, NoticeSiteCrawlService crawlService,
            NoticeArticleAiClassifier classifier, NoticeArticlePushService pushService,
            TaskPersistence persistence) {
        this.repository = repository;
        this.crawlService = crawlService;
        this.classifier = classifier;
        this.pushService = pushService;
        this.persistence = persistence;
    }

    public record UpdateSiteRequest(String siteName, String crawlUrl, Boolean enabled, Integer maxItems,
            String channelType, String publishSince) {
    }

    public record CrawlRequest(String mode, String publishSince) {
    }

    public record BatchCrawlRequest(String mode, List<Long> siteIds, String publishSince) {
    }

    public record ScheduleRequest(Boolean enabled, String cron) {
    }

    public record ClassifyRequest(Boolean force) {
    }

    public record UpdateArticleAiCategoryRequest(List<String> aiCategories) {
    }

    public record PushRequest(Boolean force, Long articleId, String province, Integer limit, Long targetId) {
    }

    public record PushConfigRequest(String endpointUrl) {
    }

    public record PushTargetRequest(String name, String endpointUrl, Boolean enabled) {
    }

    @GetMapping
    public Map<String, Object> list(
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "size", required = false) Integer size,
            @RequestParam(value = "level", required = false) String level,
            @RequestParam(value = "region", required = false) String region,
            @RequestParam(value = "category", required = false) String category,
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "enabled", required = false) String enabledRaw,
            @RequestParam(value = "status", required = false) String status) {
        int pageNo = page == null || page < 1 ? 1 : page;
        int pageSize = size == null ? 20 : Math.max(1, Math.min(size, 100));
        Boolean enabled = parseBoolean(enabledRaw, "enabled");
        if (status != null && !status.isBlank() && !SITE_STATUSES.contains(status.trim())) {
            throw new IllegalArgumentException("status 仅支持 NEVER/RUNNING/SUCCEEDED/FAILED");
        }
        NoticeSiteRepository.SiteFilter filter = new NoticeSiteRepository.SiteFilter(
                level, region, category, keyword, enabled, status);
        NoticeSiteRepository.SitePage result = repository.searchSites(filter, pageSize, (pageNo - 1) * pageSize);
        List<Map<String, Object>> items = result.items().stream().map(NoticeSiteController::siteMap).toList();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("total", result.total());
        body.put("page", pageNo);
        body.put("size", pageSize);
        body.put("items", items);
        return body;
    }

    @GetMapping("/overview")
    public Map<String, Object> overview() {
        NoticeSiteRepository.SiteStats s = repository.siteStats();
        NoticeSiteRepository.ArticleClassifyStats classifyStats = repository.articleClassifyStats();
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("totalSites", s.totalSites());
        stats.put("enabledSites", s.enabledSites());
        stats.put("crawledSites", s.crawledSites());
        stats.put("failedSites", s.failedSites());
        stats.put("totalArticles", s.totalArticles());
        stats.put("classifiedArticles", classifyStats.classified());
        stats.put("unclassifiedArticles", classifyStats.unclassified());
        stats.put("latestPublishDate", dateText(s.latestPublishDate()));
        stats.put("lastCrawledAt", format(s.lastCrawledAt()));

        Map<String, Object> facets = new LinkedHashMap<>();
        facets.put("levels", repository.distinctLevels());
        facets.put("regions", repository.distinctRegions());
        facets.put("categories", repository.distinctCategories());
        facets.put("articleRegions", repository.distinctArticleRegions());
        facets.put("aiCategories", allAiCategories());

        String activeBatchId = crawlService.activeBatchId();
        Map<String, Object> activeBatch = null;
        if (activeBatchId != null) {
            activeBatch = repository.batchStats(activeBatchId).map(NoticeSiteController::batchMap).orElse(null);
            if (activeBatch == null) {
                activeBatch = new LinkedHashMap<>();
                activeBatch.put("batchId", activeBatchId);
            }
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("stats", stats);
        body.put("facets", facets);
        body.put("schedule", repository.findSchedule().map(NoticeSiteController::scheduleMap).orElse(null));
        body.put("activeBatch", activeBatch);
        body.put("lastBatch", repository.latestBatchStats().map(NoticeSiteController::batchMap).orElse(null));
        body.put("lastRun", repository.listRuns(null, null, null, 1).stream()
                .findFirst().map(NoticeSiteController::runMap).orElse(null));
        return body;
    }

    @PutMapping("/{id}")
    public ResponseEntity<Map<String, Object>> updateSite(@PathVariable long id,
            @RequestBody(required = false) UpdateSiteRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        if (request == null) {
            throw new IllegalArgumentException("请求体不能为空");
        }
        Optional<NoticeSiteRepository.Site> found = repository.findSite(id);
        if (found.isEmpty()) {
            return notFound("NOTICE_SITE_NOT_FOUND", "站点不存在：id=" + id);
        }
        NoticeSiteRepository.Site current = found.get();
        String siteName = current.siteName();
        if (request.siteName() != null) {
            siteName = request.siteName().trim();
            if (siteName.isEmpty()) {
                throw new IllegalArgumentException("网站名称不能为空");
            }
            if (siteName.length() > 200) {
                throw new IllegalArgumentException("网站名称过长（上限 200 字符）");
            }
        }
        String crawlUrl = current.crawlUrl();
        if (request.crawlUrl() != null) {
            crawlUrl = request.crawlUrl().trim();
            validateCrawlUrl(crawlUrl);
        }
        boolean enabled = request.enabled() == null ? current.enabled() : request.enabled();
        int maxItems = request.maxItems() == null ? current.maxItems() : request.maxItems();
        if (maxItems < 1 || maxItems > 50) {
            throw new IllegalArgumentException("单次抓取条数需在 1-50 之间");
        }
        String channelType = current.channelType();
        if (request.channelType() != null) {
            channelType = request.channelType().trim().toUpperCase();
            if (!CHANNEL_GENERIC.equals(channelType) && !CHANNEL_MOST.equals(channelType)) {
                throw new IllegalArgumentException("channelType 仅支持 GENERIC 或 MOST_KJJH");
            }
        }
        LocalDate publishSince = current.publishSince();
        if (request.publishSince() != null) {
            publishSince = parseDate(request.publishSince(), "publishSince");
        }
        repository.updateSite(id, siteName, crawlUrl, enabled, maxItems, channelType, publishSince);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("siteId", id);
        detail.put("siteName", siteName);
        detail.put("crawlUrl", crawlUrl);
        detail.put("enabled", enabled);
        detail.put("maxItems", maxItems);
        detail.put("channelType", channelType);
        detail.put("publishSince", dateText(publishSince));
        audit(user, "NOTICE_SITE_UPDATED", "inloe_notice_site", detail);
        NoticeSiteRepository.Site updated = repository.findSite(id).orElse(current);
        return ResponseEntity.ok(siteMap(updated));
    }

    @PostMapping("/{id}/crawl")
    public ResponseEntity<Map<String, Object>> crawlSite(@PathVariable long id,
            @RequestBody(required = false) CrawlRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        Optional<NoticeSiteRepository.Site> found = repository.findSite(id);
        if (found.isEmpty()) {
            return notFound("NOTICE_SITE_NOT_FOUND", "站点不存在：id=" + id);
        }
        String mode = normalizeMode(request == null ? null : request.mode());
        LocalDate publishSince = parseDate(request == null ? null : request.publishSince(), "publishSince");
        NoticeSiteRepository.Site site = found.get();
        NoticeSiteCrawlService.SingleStart start = crawlService.startSite(site, mode, user.userId(), publishSince);
        LocalDate effective = publishSince != null ? publishSince : NoticeSiteCrawlService.effectivePublishSince(site);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("runId", start.runId());
        detail.put("siteId", site.id());
        detail.put("siteName", site.siteName());
        detail.put("mode", start.mode());
        detail.put("publishSince", dateText(effective));
        audit(user, "NOTICE_SITE_CRAWL_STARTED", "inloe_notice_site_run", detail);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("runId", start.runId());
        body.put("siteId", start.siteId());
        body.put("mode", start.mode());
        body.put("triggerType", start.triggerType());
        body.put("publishSince", dateText(effective));
        body.put("status", "RUNNING");
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(body);
    }

    @PostMapping("/crawl")
    public ResponseEntity<Map<String, Object>> crawlBatch(@RequestBody(required = false) BatchCrawlRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        String mode = normalizeMode(request == null ? null : request.mode());
        LocalDate publishSince = parseDate(request == null ? null : request.publishSince(), "publishSince");
        List<Long> siteIds = request == null ? null : request.siteIds();
        if (siteIds != null) {
            for (Long sid : siteIds) {
                if (sid == null || sid <= 0) {
                    throw new IllegalArgumentException("siteIds 包含非法站点 id");
                }
            }
        }
        NoticeSiteCrawlService.BatchStart start = crawlService.startBatch(
                mode, NoticeSiteCrawlService.TRIGGER_MANUAL, user.userId(), siteIds, publishSince);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("batchId", start.batchId());
        detail.put("total", start.total());
        detail.put("mode", start.mode());
        detail.put("siteIds", siteIds == null ? "ALL_ENABLED" : siteIds);
        detail.put("publishSince", dateText(publishSince));
        audit(user, "NOTICE_SITE_BATCH_STARTED", "inloe_notice_site_run", detail);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("batchId", start.batchId());
        body.put("total", start.total());
        body.put("mode", start.mode());
        body.put("triggerType", start.triggerType());
        body.put("publishSince", dateText(publishSince));
        body.put("status", "QUEUED");
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(body);
    }

    @GetMapping("/runs")
    public Map<String, Object> runs(
            @RequestParam(value = "limit", required = false) Integer limit,
            @RequestParam(value = "siteId", required = false) Long siteId,
            @RequestParam(value = "batchId", required = false) String batchId,
            @RequestParam(value = "status", required = false) String status) {
        int n = limit == null ? 20 : Math.max(1, Math.min(limit, 100));
        if (status != null && !status.isBlank() && !RUN_STATUSES.contains(status.trim())) {
            throw new IllegalArgumentException("status 仅支持 QUEUED/RUNNING/SUCCEEDED/FAILED");
        }
        List<Map<String, Object>> items = repository.listRuns(siteId, batchId, status, n).stream()
                .map(NoticeSiteController::runMap).toList();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", items);
        return body;
    }

    @GetMapping("/articles")
    public Map<String, Object> articles(
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "size", required = false) Integer size,
            @RequestParam(value = "siteId", required = false) Long siteId,
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "source", required = false) String source,
            @RequestParam(value = "region", required = false) String region,
            @RequestParam(value = "aiCategory", required = false) String aiCategory,
            @RequestParam(value = "dateFrom", required = false) String dateFrom,
            @RequestParam(value = "dateTo", required = false) String dateTo) {
        int pageNo = page == null || page < 1 ? 1 : page;
        int pageSize = size == null ? 20 : Math.max(1, Math.min(size, 100));
        LocalDate from = parseDate(dateFrom, "dateFrom");
        LocalDate to = parseDate(dateTo, "dateTo");
        if (from != null && to != null && from.isAfter(to)) {
            throw new IllegalArgumentException("开始日期不能晚于结束日期");
        }
        NoticeSiteRepository.ArticlePage result = repository.searchArticles(
                siteId, keyword, source, from, to, region, aiCategory, pageSize, (pageNo - 1) * pageSize);
        List<Map<String, Object>> items = result.items().stream()
                .map(NoticeSiteController::articleSummaryMap).toList();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("total", result.total());
        body.put("page", pageNo);
        body.put("size", pageSize);
        body.put("items", items);
        return body;
    }

    @GetMapping("/articles/{id}")
    public ResponseEntity<Map<String, Object>> articleDetail(@PathVariable long id) {
        Optional<NoticeSiteRepository.ArticleDetail> found = repository.findArticle(id);
        if (found.isEmpty()) {
            return notFound("NOTICE_ARTICLE_NOT_FOUND", "抓取内容不存在：id=" + id);
        }
        return ResponseEntity.ok(articleDetailMap(found.get()));
    }

    @GetMapping("/articles/classify/status")
    public Map<String, Object> classifyStatus() {
        return classifyStatusMap();
    }

    @PutMapping("/articles/{id}/ai-category")
    public ResponseEntity<Map<String, Object>> updateArticleAiCategory(@PathVariable long id,
            @RequestBody(required = false) UpdateArticleAiCategoryRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        Optional<NoticeSiteRepository.ArticleDetail> existing = repository.findArticle(id);
        if (existing.isEmpty()) {
            return notFound("NOTICE_ARTICLE_NOT_FOUND", "抓取内容不存在：id=" + id);
        }
        String aiCategory = normalizeManualAiCategories(request == null ? null : request.aiCategories());
        repository.updateArticleClassification(id, aiCategory);
        NoticeSiteRepository.ArticleDetail updated = repository.findArticle(id).orElseThrow();
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("articleId", id);
        detail.put("before", existing.get().aiCategory());
        detail.put("after", aiCategory);
        audit(user, "NOTICE_ARTICLE_AI_CATEGORY_UPDATED", "inloe_notice_article", detail);
        return ResponseEntity.ok(articleDetailMap(updated));
    }

    @PostMapping("/articles/classify")
    public ResponseEntity<Map<String, Object>> classifyArticles(
            @RequestBody(required = false) ClassifyRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        boolean force = request != null && Boolean.TRUE.equals(request.force());
        if (!classifier.startBackfill(force)) {
            Map<String, Object> error = new LinkedHashMap<>();
            error.put("code", "NOTICE_ARTICLE_CLASSIFY_RUNNING");
            error.put("message", "已有 AI 识别分类任务在运行，请等待完成后再发起");
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", error));
        }
        NoticeArticleAiClassifier.ClassifyStatus status = classifier.status();
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("force", force);
        detail.put("total", status.total());
        audit(user, "NOTICE_ARTICLE_CLASSIFY_STARTED", "inloe_notice_article", detail);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(classifyStatusMap());
    }

    @GetMapping("/push/config")
    public Map<String, Object> pushConfig() {
        return pushConfigMap();
    }

    @PutMapping("/push/config")
    public Map<String, Object> updatePushConfig(@RequestBody(required = false) PushConfigRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        if (request == null || request.endpointUrl() == null || request.endpointUrl().isBlank()) {
            throw new IllegalArgumentException("推送端点地址不能为空");
        }
        String endpointUrl = NoticeArticlePushService.normalizeEndpointUrl(request.endpointUrl());
        if (repository.existsPushTargetEndpoint(endpointUrl, 1L)) {
            throw new IllegalArgumentException("该推送端点已被其他推送目标使用：" + endpointUrl);
        }
        Optional<NoticeSiteRepository.PushTarget> existing = repository.findPushTarget(1L);
        String name = existing.map(NoticeSiteRepository.PushTarget::name).orElse(DEFAULT_PUSH_TARGET_NAME);
        boolean enabled = existing.map(NoticeSiteRepository.PushTarget::enabled).orElse(true);
        repository.upsertDefaultPushTarget(name, endpointUrl, enabled, user.userId());
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("targetId", 1L);
        detail.put("name", name);
        detail.put("endpointUrl", endpointUrl);
        detail.put("enabled", enabled);
        audit(user, "NOTICE_PUSH_CONFIG_UPDATED", PUSH_TARGET_OBJECT, detail);
        return pushConfigMap();
    }

    @PostMapping("/push/targets")
    public Map<String, Object> createPushTarget(@RequestBody(required = false) PushTargetRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        String name = normalizePushTargetName(request == null ? null : request.name());
        String endpointUrl = NoticeArticlePushService.normalizeEndpointUrl(
                request == null ? null : request.endpointUrl());
        boolean enabled = request == null || request.enabled() == null || request.enabled();
        pushService.ensureDefaultTargetPersisted(user.userId());
        if (repository.existsPushTargetEndpoint(endpointUrl, null)) {
            throw new IllegalArgumentException("该推送端点已被其他推送目标使用：" + endpointUrl);
        }
        long id = repository.createPushTarget(name, endpointUrl, enabled, user.userId());
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("targetId", id);
        detail.put("name", name);
        detail.put("endpointUrl", endpointUrl);
        detail.put("enabled", enabled);
        audit(user, "NOTICE_PUSH_TARGET_CREATED", PUSH_TARGET_OBJECT, detail);
        return pushConfigMap();
    }

    @PutMapping("/push/targets/{id}")
    public ResponseEntity<Map<String, Object>> updatePushTarget(@PathVariable long id,
            @RequestBody(required = false) PushTargetRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        pushService.ensureDefaultTargetPersisted(user.userId());
        Optional<NoticeSiteRepository.PushTarget> existingOpt = repository.findPushTarget(id);
        if (existingOpt.isEmpty()) {
            return notFound("NOTICE_PUSH_TARGET_NOT_FOUND", "推送目标不存在：" + id);
        }
        NoticeSiteRepository.PushTarget existing = existingOpt.get();
        String name = request != null && request.name() != null
                ? normalizePushTargetName(request.name())
                : existing.name();
        String endpointUrl = request != null && request.endpointUrl() != null
                ? NoticeArticlePushService.normalizeEndpointUrl(request.endpointUrl())
                : existing.endpointUrl();
        boolean enabled = request != null && request.enabled() != null ? request.enabled() : existing.enabled();
        if (repository.existsPushTargetEndpoint(endpointUrl, id)) {
            throw new IllegalArgumentException("该推送端点已被其他推送目标使用：" + endpointUrl);
        }
        repository.updatePushTarget(id, name, endpointUrl, enabled, user.userId());
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("targetId", id);
        detail.put("name", name);
        detail.put("endpointUrl", endpointUrl);
        detail.put("enabled", enabled);
        audit(user, "NOTICE_PUSH_TARGET_UPDATED", PUSH_TARGET_OBJECT, detail);
        return ResponseEntity.ok(pushConfigMap());
    }

    @DeleteMapping("/push/targets/{id}")
    public ResponseEntity<Map<String, Object>> deletePushTarget(@PathVariable long id,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        pushService.ensureDefaultTargetPersisted(user.userId());
        Optional<NoticeSiteRepository.PushTarget> existingOpt = repository.findPushTarget(id);
        if (existingOpt.isEmpty()) {
            return notFound("NOTICE_PUSH_TARGET_NOT_FOUND", "推送目标不存在：" + id);
        }
        if (pushService.status().targets().size() <= 1) {
            throw new IllegalArgumentException("至少保留一个推送目标；如不再推送可将其停用");
        }
        NoticeSiteRepository.PushTarget existing = existingOpt.get();
        repository.deletePushTarget(id);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("targetId", id);
        detail.put("name", existing.name());
        detail.put("endpointUrl", existing.endpointUrl());
        audit(user, "NOTICE_PUSH_TARGET_DELETED", PUSH_TARGET_OBJECT, detail);
        return ResponseEntity.ok(pushConfigMap());
    }

    @GetMapping("/articles/push/status")
    public Map<String, Object> pushStatus() {
        return pushStatusMap();
    }

    @PostMapping("/articles/push")
    public ResponseEntity<Map<String, Object>> pushArticles(
            @RequestBody(required = false) PushRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        boolean force = request != null && Boolean.TRUE.equals(request.force());
        Long articleId = request == null ? null : request.articleId();
        String province = request == null ? null : request.province();
        Integer limit = request == null ? null : request.limit();
        Long targetId = request == null ? null : request.targetId();
        NoticeArticlePushService.PushStatus current = pushService.status();
        if (!current.tokenConfigured()) {
            return pushConfigError("NOTICE_PUSH_NOT_CONFIGURED",
                    "未配置资讯推送令牌（INLOE_NOTICE_PUSH_TOKEN）");
        }
        if (targetId == null) {
            boolean hasEnabled = current.targets().stream()
                    .anyMatch(t -> t.enabled() && t.configured());
            if (!hasEnabled) {
                return pushConfigError("NOTICE_PUSH_NOT_CONFIGURED",
                        "没有启用的推送目标，请先在“推送配置”中维护");
            }
        } else {
            NoticeArticlePushService.TargetPushStatus target = current.targets().stream()
                    .filter(t -> t.targetId() == targetId)
                    .findFirst()
                    .orElse(null);
            if (target == null) {
                return notFound("NOTICE_PUSH_TARGET_NOT_FOUND", "推送目标不存在：" + targetId);
            }
            if (!target.enabled()) {
                throw new IllegalArgumentException("推送目标已停用：" + target.targetName());
            }
            if (!target.configured()) {
                throw new IllegalArgumentException("推送目标未配置端点地址：" + target.targetName());
            }
        }
        if (!pushService.start(force, articleId, province, limit, targetId)) {
            Map<String, Object> error = new LinkedHashMap<>();
            error.put("code", "NOTICE_PUSH_RUNNING");
            error.put("message", "已有资讯推送任务在运行，请等待完成后再发起");
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", error));
        }
        NoticeArticlePushService.PushStatus status = pushService.status();
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("force", force);
        detail.put("articleId", articleId);
        detail.put("province", province);
        detail.put("limit", limit);
        detail.put("targetId", targetId);
        if (targetId == null) {
            detail.put("targetIds", current.targets().stream()
                    .filter(t -> t.enabled() && t.configured())
                    .map(NoticeArticlePushService.TargetPushStatus::targetId)
                    .toList());
        }
        detail.put("total", status.total());
        detail.put("succeeded", status.succeeded());
        detail.put("failed", status.failed());
        audit(user, "NOTICE_ARTICLE_PUSH_STARTED", "inloe_notice_article", detail);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(pushStatusMap());
    }

    private static ResponseEntity<Map<String, Object>> pushConfigError(String code, String message) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", code);
        error.put("message", message);
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("error", error));
    }

    @GetMapping("/schedule")
    public Map<String, Object> schedule() {
        return repository.findSchedule().map(NoticeSiteController::scheduleMap).orElseGet(() -> {
            Map<String, Object> empty = new LinkedHashMap<>();
            empty.put("enabled", false);
            empty.put("cron", DEFAULT_CRON);
            empty.put("nextRunAt", null);
            return empty;
        });
    }

    @PutMapping("/schedule")
    public Map<String, Object> updateSchedule(@RequestBody(required = false) ScheduleRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        if (request == null || request.enabled() == null) {
            throw new IllegalArgumentException("缺少必填字段 enabled");
        }
        boolean enabled = request.enabled();
        String rawCron = request.cron();
        if (rawCron == null || rawCron.isBlank()) {
            rawCron = repository.findSchedule().map(NoticeSiteRepository.Schedule::cronExpression)
                    .orElse(DEFAULT_CRON);
        }
        String cronText = rawCron.trim().replaceAll("\\s+", " ");
        if (cronText.length() > 64) {
            throw new IllegalArgumentException("cron 表达式过长（上限 64 字符）");
        }
        LocalDateTime nextRunAt = null;
        if (enabled) {
            nextRunAt = MostNoticeCron.next(cronText, MostNoticeCron.now());
            if (nextRunAt == null) {
                throw new IllegalArgumentException("cron 表达式不会触发任何执行时间: " + cronText);
            }
        }
        repository.updateSchedule(enabled, cronText, nextRunAt, user.userId());
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("enabled", enabled);
        detail.put("cron", cronText);
        detail.put("nextRunAt", format(nextRunAt));
        audit(user, "NOTICE_SITE_SCHEDULE_UPDATED", SCHEDULE_OBJECT, detail);
        return repository.findSchedule().map(NoticeSiteController::scheduleMap).orElseGet(() -> {
            Map<String, Object> map = new LinkedHashMap<>(detail);
            map.put("updatedBy", user.userId());
            return map;
        });
    }

    private void requireAdmin(PilotUserPrincipal user) {
        if (!"ADMIN".equals(user.role())) {
            throw new AccessDeniedException("只有管理员可以维护公开公示网站或触发爬取");
        }
    }

    private void audit(PilotUserPrincipal user, String action, String object, Map<String, Object> detail) {
        persistence.recordAudit(user.tenantId(), user.userId(), "HUMAN", action, object, detail);
    }

    private static void validateCrawlUrl(String crawlUrl) {
        if (crawlUrl.isEmpty()) {
            throw new IllegalArgumentException("抓取地址不能为空");
        }
        if (crawlUrl.length() > 768) {
            throw new IllegalArgumentException("抓取地址过长（上限 768 字符）");
        }
        try {
            URI uri = URI.create(crawlUrl);
            String scheme = uri.getScheme();
            if (scheme == null || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https"))
                    || uri.getHost() == null) {
                throw new IllegalArgumentException("抓取地址需为 http/https 链接");
            }
        } catch (RuntimeException e) {
            if (e instanceof IllegalArgumentException iae && iae.getMessage() != null
                    && iae.getMessage().startsWith("抓取地址")) {
                throw iae;
            }
            throw new IllegalArgumentException("抓取地址格式不合法：" + crawlUrl);
        }
    }

    private static String normalizeMode(String raw) {
        String mode = raw == null ? "" : raw.trim().toLowerCase();
        if (mode.isEmpty()) {
            return "incremental";
        }
        if (!mode.equals("incremental") && !mode.equals("full")) {
            throw new IllegalArgumentException("mode 仅支持 incremental 或 full");
        }
        return mode;
    }

    private static Boolean parseBoolean(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String v = raw.trim().toLowerCase();
        if (v.equals("true") || v.equals("1")) {
            return true;
        }
        if (v.equals("false") || v.equals("0")) {
            return false;
        }
        throw new IllegalArgumentException(field + " 仅支持 true/false");
    }

    private static LocalDate parseDate(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        LocalDate date = MostNoticeCrawler.parseDate(raw.trim());
        if (date == null) {
            throw new IllegalArgumentException(field + " 应为 YYYY-MM-DD 格式的日期：" + raw);
        }
        return date;
    }

    private static ResponseEntity<Map<String, Object>> notFound(String code, String message) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(Map.of("error", Map.of("code", code, "message", message)));
    }

    private static Map<String, Object> siteMap(NoticeSiteRepository.Site s) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", s.id());
        map.put("siteKey", s.siteKey());
        map.put("level", s.level());
        map.put("region", s.region());
        map.put("category", s.category());
        map.put("institution", s.institution());
        map.put("siteName", s.siteName());
        map.put("homepageUrl", s.homepageUrl());
        map.put("crawlUrl", s.crawlUrl());
        map.put("focusAreas", s.focusAreas());
        map.put("remark", s.remark());
        map.put("channelType", s.channelType());
        map.put("enabled", s.enabled());
        map.put("maxItems", s.maxItems());
        map.put("publishSince", dateText(s.publishSince()));
        map.put("effectivePublishSince", dateText(NoticeSiteCrawlService.effectivePublishSince(s)));
        map.put("lastStatus", s.lastStatus());
        map.put("lastError", s.lastError());
        map.put("lastCrawlAt", format(s.lastCrawlAt()));
        map.put("lastNewCount", s.lastNewCount());
        map.put("articleCount", s.articleCount());
        map.put("updatedAt", format(s.updatedAt()));
        return map;
    }

    private Map<String, Object> classifyStatusMap() {
        NoticeArticleAiClassifier.ClassifyStatus s = classifier.status();
        NoticeSiteRepository.ArticleClassifyStats stats = repository.articleClassifyStats();
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("running", s.running());
        map.put("total", s.total());
        map.put("processed", s.processed());
        map.put("succeeded", s.succeeded());
        map.put("failed", s.failed());
        map.put("startedAt", s.startedAt());
        map.put("finishedAt", s.finishedAt());
        map.put("providerId", s.providerId());
        map.put("model", s.model());
        map.put("error", s.error());
        map.put("message", s.message());
        map.put("force", s.force());
        map.put("articleTotal", stats.total());
        map.put("classified", stats.classified());
        map.put("unclassified", stats.unclassified());
        map.put("labels", allAiCategories());
        return map;
    }

    private Map<String, Object> pushStatusMap() {
        NoticeArticlePushService.PushStatus s = pushService.status();
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("configured", s.configured());
        map.put("running", s.running());
        map.put("total", s.total());
        map.put("processed", s.processed());
        map.put("succeeded", s.succeeded());
        map.put("failed", s.failed());
        map.put("startedAt", s.startedAt());
        map.put("finishedAt", s.finishedAt());
        map.put("message", s.message());
        map.put("error", s.error());
        map.put("force", s.force());
        map.put("tokenConfigured", s.tokenConfigured());
        List<Map<String, Object>> targetMaps = new ArrayList<>();
        NoticeSiteRepository.PushStats primaryStats = null;
        for (NoticeArticlePushService.TargetPushStatus t : s.targets()) {
            NoticeSiteRepository.PushStats stats = repository.pushStats(t.targetId());
            if (primaryStats == null) {
                primaryStats = stats;
            }
            Map<String, Object> tm = new LinkedHashMap<>();
            tm.put("targetId", t.targetId());
            tm.put("name", t.targetName());
            tm.put("endpointUrl", t.endpointUrl());
            tm.put("enabled", t.enabled());
            tm.put("source", t.source());
            tm.put("configured", t.configured());
            tm.put("running", t.running());
            tm.put("total", t.total());
            tm.put("processed", t.processed());
            tm.put("succeeded", t.succeeded());
            tm.put("failed", t.failed());
            tm.put("startedAt", t.startedAt());
            tm.put("finishedAt", t.finishedAt());
            tm.put("message", t.message());
            tm.put("error", t.error());
            tm.put("force", t.force());
            tm.put("updatedBy", t.updatedBy());
            tm.put("updatedAt", t.updatedAt());
            tm.put("eligibleArticles", stats.eligibleArticles());
            tm.put("pushedArticles", stats.pushedArticles());
            tm.put("totalDocuments", stats.totalDocuments());
            tm.put("pushedDocuments", stats.pushedDocuments());
            tm.put("failedDocuments", stats.failedDocuments());
            tm.put("lastPushedAt", format(stats.lastPushedAt()));
            targetMaps.add(tm);
        }
        NoticeArticlePushService.TargetPushStatus primary = s.targets().isEmpty() ? null : s.targets().get(0);
        map.put("targetCount", targetMaps.size());
        map.put("targets", targetMaps);
        map.put("eligibleArticles", primaryStats == null ? 0 : primaryStats.eligibleArticles());
        map.put("pushedArticles", primaryStats == null ? 0 : primaryStats.pushedArticles());
        map.put("totalDocuments", primaryStats == null ? 0 : primaryStats.totalDocuments());
        map.put("pushedDocuments", primaryStats == null ? 0 : primaryStats.pushedDocuments());
        map.put("failedDocuments", primaryStats == null ? 0 : primaryStats.failedDocuments());
        map.put("lastPushedAt", primaryStats == null ? null : format(primaryStats.lastPushedAt()));
        map.put("endpointUrl", primary == null ? "" : primary.endpointUrl());
        map.put("endpointSource", primary == null ? "" : primary.source());
        return map;
    }

    private Map<String, Object> pushConfigMap() {
        NoticeArticlePushService.PushStatus s = pushService.status();
        NoticeArticlePushService.TargetPushStatus primary = s.targets().isEmpty() ? null : s.targets().get(0);
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("endpointUrl", primary == null ? "" : primary.endpointUrl());
        map.put("source", primary == null ? "" : primary.source());
        map.put("tokenConfigured", s.tokenConfigured());
        map.put("updatedBy", primary == null ? null : primary.updatedBy());
        map.put("updatedAt", primary == null ? null : primary.updatedAt());
        List<Map<String, Object>> targets = new ArrayList<>();
        for (NoticeArticlePushService.TargetPushStatus t : s.targets()) {
            Map<String, Object> tm = new LinkedHashMap<>();
            tm.put("id", t.targetId());
            tm.put("name", t.targetName());
            tm.put("endpointUrl", t.endpointUrl());
            tm.put("enabled", t.enabled());
            tm.put("source", t.source());
            tm.put("configured", t.configured());
            tm.put("updatedBy", t.updatedBy());
            tm.put("updatedAt", t.updatedAt());
            targets.add(tm);
        }
        map.put("targets", targets);
        return map;
    }

    private static String normalizePushTargetName(String raw) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty()) {
            throw new IllegalArgumentException("推送目标名称不能为空");
        }
        if (value.length() > 128) {
            throw new IllegalArgumentException("推送目标名称过长（上限 128 字符）");
        }
        return value;
    }

    private List<String> allAiCategories() {
        java.util.LinkedHashSet<String> labels = new java.util.LinkedHashSet<>(NoticeArticleAiClassifier.taxonomy());
        labels.addAll(repository.distinctAiCategories());
        return new ArrayList<>(labels);
    }

    static String normalizeManualAiCategories(List<String> rawCategories) {
        if (rawCategories == null || rawCategories.isEmpty()) {
            throw new IllegalArgumentException("请至少选择一个 AI 分类");
        }
        java.util.LinkedHashSet<String> selected = new java.util.LinkedHashSet<>();
        for (String raw : rawCategories) {
            if (raw == null) {
                continue;
            }
            for (String token : raw.split("[,，、;；]")) {
                String trimmed = token.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                String canonical = NoticeArticleAiClassifier.canonicalLabel(trimmed);
                if (canonical == null) {
                    throw new IllegalArgumentException("无法识别的 AI 分类：" + trimmed
                            + "；可用分类：" + String.join("、", NoticeArticleAiClassifier.taxonomy()));
                }
                selected.add(canonical);
            }
        }
        if (selected.isEmpty()) {
            throw new IllegalArgumentException("请至少选择一个 AI 分类");
        }
        List<String> ordered = new ArrayList<>();
        for (String label : NoticeArticleAiClassifier.taxonomy()) {
            if (selected.contains(label)) {
                ordered.add(label);
            }
        }
        return String.join(",", ordered);
    }

    private static Map<String, Object> articleSummaryMap(NoticeSiteRepository.ArticleSummary a) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", a.id());
        map.put("siteId", a.siteId());
        map.put("siteName", a.siteName());
        map.put("region", a.region());
        map.put("title", a.title());
        map.put("url", a.url());
        map.put("publishDate", dateText(a.publishDate()));
        map.put("source", a.source());
        map.put("aiCategory", a.aiCategory());
        map.put("aiClassifiedAt", format(a.aiClassifiedAt()));
        map.put("excerpt", a.excerpt());
        map.put("contentLength", a.contentLength());
        map.put("external", a.external());
        map.put("firstCrawledAt", format(a.firstCrawledAt()));
        map.put("lastCrawledAt", format(a.lastCrawledAt()));
        return map;
    }

    private static Map<String, Object> articleDetailMap(NoticeSiteRepository.ArticleDetail a) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", a.id());
        map.put("siteId", a.siteId());
        map.put("siteName", a.siteName());
        map.put("institution", a.institution());
        map.put("region", a.region());
        map.put("aiCategory", a.aiCategory());
        map.put("aiClassifiedAt", format(a.aiClassifiedAt()));
        map.put("category", a.category());
        map.put("crawlUrl", a.crawlUrl());
        map.put("homepageUrl", a.homepageUrl());
        map.put("title", a.title());
        map.put("url", a.url());
        map.put("publishDate", dateText(a.publishDate()));
        map.put("source", a.source());
        map.put("content", a.content());
        map.put("contentLength", a.contentLength());
        map.put("external", a.external());
        map.put("firstCrawledAt", format(a.firstCrawledAt()));
        map.put("lastCrawledAt", format(a.lastCrawledAt()));
        return map;
    }

    private static Map<String, Object> runMap(NoticeSiteRepository.Run r) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", r.id());
        map.put("batchId", r.batchId());
        map.put("siteId", r.siteId());
        map.put("siteName", r.siteName());
        map.put("region", r.region());
        map.put("category", r.category());
        map.put("crawlUrl", r.crawlUrl());
        map.put("triggerType", r.triggerType());
        map.put("mode", r.mode());
        map.put("status", r.status());
        map.put("pagesTotal", r.pagesTotal());
        map.put("listTotal", r.listTotal());
        map.put("inserted", r.insertedCount());
        map.put("updated", r.updatedCount());
        map.put("detailFailed", r.detailFailed());
        map.put("external", r.externalCount());
        map.put("errorMessage", r.errorMessage());
        map.put("operator", r.operator());
        map.put("startedAt", format(r.startedAt()));
        map.put("finishedAt", format(r.finishedAt()));
        map.put("createdAt", format(r.createdAt()));
        return map;
    }

    private static Map<String, Object> batchMap(NoticeSiteRepository.BatchStats b) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("batchId", b.batchId());
        map.put("total", b.total());
        map.put("queued", b.queued());
        map.put("running", b.running());
        map.put("succeeded", b.succeeded());
        map.put("failed", b.failed());
        map.put("startedAt", format(b.startedAt()));
        map.put("finishedAt", format(b.finishedAt()));
        return map;
    }

    private static Map<String, Object> scheduleMap(NoticeSiteRepository.Schedule schedule) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("enabled", schedule.enabled());
        map.put("cron", schedule.cronExpression());
        map.put("nextRunAt", format(schedule.nextRunAt()));
        map.put("updatedBy", schedule.updatedBy());
        map.put("updatedAt", format(schedule.updatedAt()));
        return map;
    }

    private static String dateText(LocalDate date) {
        return date == null ? null : date.toString();
    }

    private static String format(LocalDateTime time) {
        return time == null ? null : TS.format(time);
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<Map<String, Object>> denied(AccessDeniedException e) {
        String message = e.getMessage() == null || e.getMessage().isBlank() ? "无权访问该资源" : e.getMessage();
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(Map.of("error", Map.of("code", "FORBIDDEN", "message", message)));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> badRequest(IllegalArgumentException e) {
        String message = e.getMessage() == null || e.getMessage().isBlank() ? "请求参数不合法" : e.getMessage();
        return ResponseEntity.badRequest()
                .body(Map.of("error", Map.of("code", "BAD_REQUEST", "message", message)));
    }

    @ExceptionHandler(SiteCrawlConflictException.class)
    public ResponseEntity<Map<String, Object>> siteConflict(SiteCrawlConflictException e) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", "NOTICE_SITE_CRAWL_RUNNING");
        error.put("message", e.getMessage());
        error.put("siteId", e.siteId());
        if (e.runId() != null) {
            error.put("runId", e.runId());
        }
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", error));
    }

    @ExceptionHandler(BatchConflictException.class)
    public ResponseEntity<Map<String, Object>> batchConflict(BatchConflictException e) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", "NOTICE_SITE_BATCH_RUNNING");
        error.put("message", e.getMessage());
        if (e.batchId() != null) {
            error.put("batchId", e.batchId());
        }
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", error));
    }

    @ExceptionHandler(DataAccessException.class)
    public ResponseEntity<Map<String, Object>> unavailable(DataAccessException e) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("error", Map.of(
                "code", "NOTICE_SITE_UNAVAILABLE",
                "message", "公开公示网站数据表尚未初始化或暂不可用，请先执行 db/migrations/20261237_notice_sites.sql")));
    }
}
