package com.inloe.poc.web;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.notice.CrawlConflictException;
import com.inloe.poc.notice.MostNoticeCrawlService;
import com.inloe.poc.notice.MostNoticeCrawler;
import com.inloe.poc.notice.MostNoticeCron;
import com.inloe.poc.notice.MostNoticeRepository;
import com.inloe.poc.persistence.TaskPersistence;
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
 * 科技部通知公告：数据浏览与检索（登录用户只读），定时配置与立即爬取（ADMIN，写操作留审计）。
 * 数据由 inloe-api 内置爬虫抓取并写入 inloe_most_notice，定时由 inloe_most_notice_schedule 驱动。
 */
@RestController
@RequestMapping("/api/most-notices")
public class MostNoticeController {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final String SCHEDULE_OBJECT = "inloe_most_notice_schedule";

    private final MostNoticeRepository repository;
    private final MostNoticeCrawlService crawlService;
    private final TaskPersistence persistence;

    public MostNoticeController(MostNoticeRepository repository, MostNoticeCrawlService crawlService,
            TaskPersistence persistence) {
        this.repository = repository;
        this.crawlService = crawlService;
        this.persistence = persistence;
    }

    public record ScheduleRequest(Boolean enabled, String cron) {
    }

    public record CrawlRequest(String mode) {
    }

    @GetMapping
    public Map<String, Object> list(
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "size", required = false) Integer size,
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "source", required = false) String source,
            @RequestParam(value = "dateFrom", required = false) String dateFrom,
            @RequestParam(value = "dateTo", required = false) String dateTo) {
        int pageNo = page == null || page < 1 ? 1 : page;
        int pageSize = size == null ? 20 : Math.max(1, Math.min(size, 100));
        LocalDate from = parseDate(dateFrom, "dateFrom");
        LocalDate to = parseDate(dateTo, "dateTo");
        if (from != null && to != null && from.isAfter(to)) {
            throw new IllegalArgumentException("开始日期不能晚于结束日期");
        }
        MostNoticeRepository.SearchResult result = repository.search(
                keyword, source, from, to, pageSize, (pageNo - 1) * pageSize);
        List<Map<String, Object>> items = new ArrayList<>();
        for (MostNoticeRepository.NoticeSummary item : result.items()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", item.id());
            row.put("title", item.title());
            row.put("url", item.url());
            row.put("publishDate", dateText(item.publishDate()));
            row.put("source", item.source());
            row.put("excerpt", item.excerpt());
            row.put("contentLength", item.contentLength());
            row.put("external", item.external());
            row.put("firstCrawledAt", format(item.firstCrawledAt()));
            row.put("lastCrawledAt", format(item.lastCrawledAt()));
            items.add(row);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("total", result.total());
        body.put("page", pageNo);
        body.put("size", pageSize);
        body.put("items", items);
        return body;
    }

    @GetMapping("/stats")
    public Map<String, Object> stats() {
        MostNoticeRepository.Stats stats = repository.stats();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("total", stats.total());
        body.put("externalCount", stats.externalCount());
        body.put("earliestPublishDate", dateText(stats.earliestPublishDate()));
        body.put("latestPublishDate", dateText(stats.latestPublishDate()));
        body.put("lastCrawledAt", format(stats.lastCrawledAt()));
        body.put("running", crawlService.isRunning());
        body.put("runningRunId", crawlService.runningRunId());
        body.put("schedule", repository.findSchedule().map(MostNoticeController::scheduleMap).orElse(null));
        body.put("lastRun", repository.latestRun().map(MostNoticeController::runMap).orElse(null));
        body.put("lastSuccess", repository.latestRunByStatus("SUCCEEDED").map(MostNoticeController::runMap).orElse(null));
        return body;
    }

    @GetMapping("/schedule")
    public Map<String, Object> schedule() {
        return repository.findSchedule().map(MostNoticeController::scheduleMap)
                .orElseGet(() -> {
                    Map<String, Object> empty = new LinkedHashMap<>();
                    empty.put("enabled", false);
                    empty.put("cron", MostNoticeCron.DEFAULT_CRON);
                    empty.put("nextRunAt", null);
                    return empty;
                });
    }

    @PutMapping("/schedule")
    public Map<String, Object> updateSchedule(@RequestBody ScheduleRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        if (request == null || request.enabled() == null) {
            throw new IllegalArgumentException("缺少必填字段 enabled");
        }
        boolean enabled = request.enabled();
        String rawCron = request.cron();
        if (rawCron == null || rawCron.isBlank()) {
            rawCron = repository.findSchedule().map(MostNoticeRepository.Schedule::cronExpression)
                    .orElse(MostNoticeCron.DEFAULT_CRON);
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
        audit(user, "MOST_NOTICE_SCHEDULE_UPDATED", SCHEDULE_OBJECT, detail);
        return repository.findSchedule().map(MostNoticeController::scheduleMap).orElseGet(() -> {
            Map<String, Object> map = new LinkedHashMap<>(detail);
            map.put("updatedBy", user.userId());
            return map;
        });
    }

    @PostMapping("/crawl")
    public ResponseEntity<Map<String, Object>> crawl(@RequestBody(required = false) CrawlRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireAdmin(user);
        String mode = request == null || request.mode() == null ? "" : request.mode().trim().toLowerCase();
        if (mode.isEmpty()) {
            mode = "incremental";
        }
        if (!mode.equals("incremental") && !mode.equals("full")) {
            throw new IllegalArgumentException("mode 仅支持 incremental 或 full");
        }
        MostNoticeCrawlService.CrawlStart start = crawlService.start(
                mode, MostNoticeCrawlService.TRIGGER_MANUAL, user.userId());
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("runId", start.runId());
        detail.put("mode", start.mode());
        audit(user, "MOST_NOTICE_CRAWL_STARTED", "inloe_most_notice", detail);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("runId", start.runId());
        body.put("mode", start.mode());
        body.put("triggerType", start.triggerType());
        body.put("status", "RUNNING");
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(body);
    }

    @GetMapping("/runs")
    public Map<String, Object> runs(@RequestParam(value = "limit", required = false) Integer limit) {
        int n = limit == null ? 10 : Math.max(1, Math.min(limit, 50));
        List<Map<String, Object>> items = repository.listRuns(n).stream().map(MostNoticeController::runMap).toList();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", items);
        return body;
    }

    @GetMapping("/{id}")
    public ResponseEntity<Map<String, Object>> detail(@PathVariable long id) {
        Optional<MostNoticeRepository.NoticeDetail> found = repository.findById(id);
        if (found.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("error", Map.of("code", "MOST_NOTICE_NOT_FOUND", "message", "通知公告不存在：id=" + id)));
        }
        MostNoticeRepository.NoticeDetail d = found.get();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", d.id());
        body.put("title", d.title());
        body.put("url", d.url());
        body.put("publishDate", dateText(d.publishDate()));
        body.put("source", d.source());
        body.put("content", d.content());
        body.put("contentLength", d.contentLength());
        body.put("external", d.external());
        body.put("firstCrawledAt", format(d.firstCrawledAt()));
        body.put("lastCrawledAt", format(d.lastCrawledAt()));
        return ResponseEntity.ok(body);
    }

    private void requireAdmin(PilotUserPrincipal user) {
        if (!"ADMIN".equals(user.role())) {
            throw new AccessDeniedException("只有管理员可以配置通知公告定时爬取或手动触发爬取");
        }
    }

    private void audit(PilotUserPrincipal user, String action, String object, Map<String, Object> detail) {
        persistence.recordAudit(user.tenantId(), user.userId(), "HUMAN", action, object, detail);
    }

    private static Map<String, Object> scheduleMap(MostNoticeRepository.Schedule schedule) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("enabled", schedule.enabled());
        map.put("cron", schedule.cronExpression());
        map.put("nextRunAt", format(schedule.nextRunAt()));
        map.put("updatedBy", schedule.updatedBy());
        map.put("updatedAt", format(schedule.updatedAt()));
        return map;
    }

    private static Map<String, Object> runMap(MostNoticeRepository.Run run) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", run.id());
        map.put("triggerType", run.triggerType());
        map.put("mode", run.mode());
        map.put("status", run.status());
        map.put("pagesTotal", run.pagesTotal());
        map.put("listTotal", run.listTotal());
        map.put("inserted", run.insertedCount());
        map.put("updated", run.updatedCount());
        map.put("detailFailed", run.detailFailed());
        map.put("external", run.externalCount());
        map.put("errorMessage", run.errorMessage());
        map.put("operator", run.operator());
        map.put("startedAt", format(run.startedAt()));
        map.put("finishedAt", format(run.finishedAt()));
        return map;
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

    @ExceptionHandler(CrawlConflictException.class)
    public ResponseEntity<Map<String, Object>> conflict(CrawlConflictException e) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", "MOST_NOTICE_CRAWL_RUNNING");
        error.put("message", e.getMessage());
        if (e.runId() != null) {
            error.put("runId", e.runId());
        }
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", error));
    }

    @ExceptionHandler(DataAccessException.class)
    public ResponseEntity<Map<String, Object>> unavailable(DataAccessException e) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("error", Map.of(
                "code", "MOST_NOTICE_UNAVAILABLE",
                "message", "科技部通知公告数据表尚未初始化或暂不可用，请先执行 db/migrations/20261236_most_notice.sql")));
    }
}
