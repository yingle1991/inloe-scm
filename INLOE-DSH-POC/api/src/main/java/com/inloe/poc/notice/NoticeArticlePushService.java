package com.inloe.poc.notice;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 公开公示资讯推送服务：将已抓取内容按“文章 + AI分类标签”拆分，批量 PUT 到各推送目标的外部文档端点
 * （documents/bulk）。每个目标独立保存推送记录与内容指纹，增量推送未成功、失败或内容发生变化的文档，
 * 支持按目标单独推送或向全部启用目标推送，并支持重新全量推送。
 */
@Service
public class NoticeArticlePushService {

    private static final Logger log = LoggerFactory.getLogger(NoticeArticlePushService.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter ISO_UTC =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneOffset.UTC);
    private static final int MAX_CONSECUTIVE_FAILED_BATCHES = 3;
    private static final String DEFAULT_TARGET_NAME = "默认推送目标";
    private static final String SOURCE_DATABASE = "DATABASE";
    private static final String SOURCE_ENVIRONMENT = "ENVIRONMENT";

    private final NoticeSiteRepository repository;
    private final NoticePushProperties props;
    private final HttpClient http;
    private final ExecutorService jobExecutor;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicReference<RunState> runState;

    public record TargetPushStatus(
            long targetId,
            String targetName,
            String endpointUrl,
            boolean enabled,
            String source,
            String updatedBy,
            String updatedAt,
            boolean configured,
            boolean running,
            int total,
            int processed,
            int succeeded,
            int failed,
            String startedAt,
            String finishedAt,
            String message,
            String error,
            boolean force) {
    }

    public record PushStatus(
            boolean configured,
            boolean running,
            int total,
            int processed,
            int succeeded,
            int failed,
            String startedAt,
            String finishedAt,
            String message,
            String error,
            boolean force,
            boolean tokenConfigured,
            List<TargetPushStatus> targets) {
    }

    record PendingDocument(
            long articleId,
            String labelKey,
            String labelValue,
            String contentHash,
            Map<String, Object> payload) {
    }

    private record HttpResult(boolean ok, String error) {
    }

    private record ResolvedTarget(
            long id,
            String name,
            String endpointUrl,
            boolean enabled,
            String source,
            String updatedBy,
            String updatedAt) {
    }

    private record TargetRuntime(
            boolean running,
            int total,
            int processed,
            int succeeded,
            int failed,
            String startedAt,
            String finishedAt,
            String message,
            String error,
            boolean force) {
    }

    private record RunState(
            boolean running,
            String startedAt,
            String finishedAt,
            String message,
            String error,
            boolean force,
            List<Long> selectedTargetIds,
            Map<Long, TargetRuntime> targets) {
    }

    private record PreparedTarget(ResolvedTarget target, List<PendingDocument> documents) {
    }

    private record TargetOutcome(int processed, int succeeded, int failed, boolean aborted, String error) {
    }

    public NoticeArticlePushService(NoticeSiteRepository repository, NoticePushProperties props) {
        this.repository = repository;
        this.props = props;
        HttpClient.Builder clientBuilder = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(props.timeoutSeconds()))
                .version(HttpClient.Version.HTTP_1_1);
        if (!props.proxyUrl().isEmpty()) {
            URI proxy = URI.create(props.proxyUrl());
            if (proxy.getHost() == null) {
                throw new IllegalArgumentException("资讯推送代理地址不合法：" + props.proxyUrl());
            }
            int port = proxy.getPort() > 0 ? proxy.getPort() : ("https".equalsIgnoreCase(proxy.getScheme()) ? 443 : 80);
            clientBuilder.proxy(ProxySelector.of(new InetSocketAddress(proxy.getHost(), port)));
        }
        this.http = clientBuilder.build();
        AtomicInteger seq = new AtomicInteger();
        this.jobExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "notice-article-push-job-" + seq.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
        this.runState = new AtomicReference<>(new RunState(false, null, null, "尚未发起推送",
                null, false, List.of(), Map.of()));
    }

    @PreDestroy
    void shutdown() {
        jobExecutor.shutdownNow();
    }

    public boolean configured() {
        return tokenConfigured() && resolveTargets().stream()
                .anyMatch(t -> t.enabled() && !t.endpointUrl().isBlank());
    }

    public boolean tokenConfigured() {
        return !props.token().isEmpty();
    }

    public void ensureDefaultTargetPersisted(String actor) {
        List<NoticeSiteRepository.PushTarget> saved = repository.listPushTargets();
        if (saved != null && !saved.isEmpty()) {
            return;
        }
        String envUrl = props.url();
        if (envUrl == null || envUrl.isBlank()) {
            return;
        }
        repository.upsertDefaultPushTarget(DEFAULT_TARGET_NAME, normalizeEndpointUrl(envUrl), true, actor);
    }

    public PushStatus status() {
        RunState state = runState.get();
        boolean tokenConfigured = tokenConfigured();
        List<ResolvedTarget> targets = resolveTargets();
        Map<Long, TargetRuntime> runtimes = state.targets();
        List<TargetPushStatus> targetStatuses = new ArrayList<>();
        for (ResolvedTarget target : targets) {
            TargetRuntime runtime = runtimes.getOrDefault(target.id(), idleRuntime());
            boolean targetConfigured = tokenConfigured && !target.endpointUrl().isBlank();
            targetStatuses.add(new TargetPushStatus(
                    target.id(),
                    target.name(),
                    target.endpointUrl(),
                    target.enabled(),
                    target.source(),
                    target.updatedBy(),
                    target.updatedAt(),
                    targetConfigured,
                    runtime.running(),
                    runtime.total(),
                    runtime.processed(),
                    runtime.succeeded(),
                    runtime.failed(),
                    runtime.startedAt(),
                    runtime.finishedAt(),
                    runtime.message(),
                    runtime.error(),
                    runtime.force()));
        }
        int total = 0;
        int processed = 0;
        int succeeded = 0;
        int failed = 0;
        for (Long targetId : state.selectedTargetIds()) {
            TargetRuntime runtime = runtimes.get(targetId);
            if (runtime == null) {
                continue;
            }
            total += runtime.total();
            processed += runtime.processed();
            succeeded += runtime.succeeded();
            failed += runtime.failed();
        }
        boolean anyRunning = state.running()
                || targetStatuses.stream().anyMatch(TargetPushStatus::running);
        boolean configured = tokenConfigured && targetStatuses.stream()
                .anyMatch(t -> t.enabled() && t.configured());
        return new PushStatus(
                configured,
                anyRunning,
                total,
                processed,
                succeeded,
                failed,
                state.startedAt(),
                state.finishedAt(),
                state.message(),
                state.error(),
                state.force(),
                tokenConfigured,
                List.copyOf(targetStatuses));
    }

    private List<ResolvedTarget> resolveTargets() {
        try {
            List<NoticeSiteRepository.PushTarget> saved = repository.listPushTargets();
            if (saved != null && !saved.isEmpty()) {
                return saved.stream().map(t -> new ResolvedTarget(
                        t.id(),
                        t.name(),
                        t.endpointUrl(),
                        t.enabled(),
                        SOURCE_DATABASE,
                        t.updatedBy(),
                        format(t.updatedAt()))).toList();
            }
        } catch (RuntimeException e) {
            // 目标表尚未初始化或数据库暂时不可用时回退环境变量端点
            log.debug("读取推送目标配置失败，回退环境变量: {}", safeMessage(e));
        }
        String envUrl = props.url();
        if (envUrl == null || envUrl.isBlank()) {
            return List.of();
        }
        return List.of(new ResolvedTarget(1L, DEFAULT_TARGET_NAME, envUrl, true,
                SOURCE_ENVIRONMENT, "", null));
    }

    /** 允许管理员只填 http://host:port，自动补全外部文档端点路径。 */
    public static String normalizeEndpointUrl(String raw) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty()) {
            throw new IllegalArgumentException("推送端点地址不能为空");
        }
        if (value.length() > 512) {
            throw new IllegalArgumentException("推送端点地址过长（上限 512 字符）");
        }
        if (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        URI uri;
        try {
            uri = URI.create(value);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("推送端点地址格式不合法：" + raw);
        }
        String scheme = uri.getScheme();
        if (scheme == null || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))
                || uri.getHost() == null) {
            throw new IllegalArgumentException("推送端点地址需为 http:// 或 https:// 链接");
        }
        String path = uri.getPath();
        if (path == null || path.isEmpty() || "/".equals(path)) {
            value += "/api/admin/documents/bulk";
            if (value.length() > 512) {
                throw new IllegalArgumentException("推送端点地址过长（上限 512 字符）");
            }
        }
        return value;
    }

    /** 启动增量或全量推送任务；已有任务运行时返回 false。 */
    public boolean start(boolean force) {
        return start(force, null, null, null, null);
    }

    /** 按文章/地区筛选并限制文档数，便于试推指定资讯；为 null 时不限制。 */
    public boolean start(boolean force, Long articleId, String province, Integer limit) {
        return start(force, articleId, province, limit, null);
    }

    public boolean start(boolean force, Long articleId, String province, Integer limit, Long targetId) {
        return start(force, articleId, province, limit, targetId, "MANUAL");
    }

    public boolean start(boolean force, Long articleId, String province, Integer limit, Long targetId,
            String trigger) {
        String triggerLabel = trigger == null || trigger.isBlank() ? "MANUAL" : trigger;
        if (!tokenConfigured()) {
            throw new IllegalArgumentException("未配置资讯推送令牌（INLOE_NOTICE_PUSH_TOKEN）");
        }
        if (limit != null && limit < 1) {
            throw new IllegalArgumentException("推送条数上限必须大于 0");
        }
        List<ResolvedTarget> allTargets = resolveTargets();
        List<ResolvedTarget> selected;
        if (targetId != null) {
            selected = allTargets.stream().filter(t -> t.id() == targetId).toList();
            if (selected.isEmpty()) {
                throw new IllegalArgumentException("推送目标不存在：" + targetId);
            }
        } else {
            selected = allTargets.stream()
                    .filter(t -> t.enabled() && !t.endpointUrl().isBlank())
                    .toList();
            if (selected.isEmpty()) {
                throw new IllegalArgumentException("没有启用的推送目标，请先在“推送配置”中维护");
            }
        }
        for (ResolvedTarget target : selected) {
            if (!target.enabled()) {
                throw new IllegalArgumentException("推送目标已停用：" + target.name());
            }
            if (target.endpointUrl().isBlank()) {
                throw new IllegalArgumentException("推送目标未配置端点地址：" + target.name());
            }
        }
        if (!running.compareAndSet(false, true)) {
            log.info("公开公示资讯推送跳过 trigger={} reason=已有推送任务在运行", triggerLabel);
            return false;
        }
        try {
            List<NoticeSiteRepository.PushCandidate> candidates = repository.listPushCandidates();
            if (articleId != null) {
                candidates = candidates.stream().filter(c -> c.id() == articleId).toList();
            }
            if (province != null && !province.isBlank()) {
                String provinceFilter = NoticeRegionResolver.normalizeRegion(province);
                candidates = candidates.stream()
                        .filter(c -> c.region() != null && c.region().contains(provinceFilter))
                        .toList();
            }
            List<PreparedTarget> prepared = new ArrayList<>();
            int totalPending = 0;
            for (ResolvedTarget target : selected) {
                List<PendingDocument> documents = buildPendingDocuments(
                        candidates, repository.listPushRecords(target.id()), force);
                if (limit != null && documents.size() > limit) {
                    documents = new ArrayList<>(documents.subList(0, limit));
                }
                prepared.add(new PreparedTarget(target, documents));
                totalPending += documents.size();
            }
            LocalDateTime startedAt = LocalDateTime.now(MostNoticeCron.ZONE);
            Map<Long, TargetRuntime> nextRuntimes = new LinkedHashMap<>(runState.get().targets());
            for (PreparedTarget item : prepared) {
                int count = item.documents().size();
                TargetRuntime runtime = count == 0
                        ? new TargetRuntime(false, 0, 0, 0, 0, format(startedAt), format(startedAt),
                                "没有待推送内容（全部已推送且内容未变化）", null, force)
                        : new TargetRuntime(true, count, 0, 0, 0, format(startedAt), null,
                                "已开始推送资讯，共 " + count + " 条文档", null, force);
                nextRuntimes.put(item.target().id(), runtime);
            }
            List<Long> selectedIds = selected.stream().map(ResolvedTarget::id).toList();
            String targetSummary = selected.stream()
                    .map(t -> t.id() + ":" + t.name())
                    .reduce((a, b) -> a + "," + b)
                    .orElse("-");
            if (totalPending == 0) {
                runState.set(new RunState(false, format(startedAt), format(startedAt),
                        "没有待推送内容（全部已推送且内容未变化）", null, force,
                        selectedIds, Map.copyOf(nextRuntimes)));
                running.set(false);
                log.info("公开公示资讯推送跳过 trigger={} force={} targets={} reason=没有待推送内容（全部已推送且内容未变化）",
                        triggerLabel, force, targetSummary);
                return true;
            }
            String initialMessage = selected.size() == 1
                    ? "已开始推送资讯，共 " + prepared.get(0).documents().size() + " 条文档"
                    : "已开始向 " + selected.size() + " 个目标推送资讯，共 " + totalPending + " 条文档";
            runState.set(new RunState(true, format(startedAt), null, initialMessage, null, force,
                    selectedIds, Map.copyOf(nextRuntimes)));
            log.info("公开公示资讯推送开始 trigger={} force={} targets={} pendingDocuments={} articleId={} province={} limit={}",
                    triggerLabel, force, targetSummary, totalPending, articleId, province, limit);
            jobExecutor.submit(() -> runPush(prepared, force, startedAt, triggerLabel));
            return true;
        } catch (RuntimeException e) {
            running.set(false);
            runState.updateAndGet(s -> new RunState(false, s.startedAt(), s.finishedAt(),
                    "推送任务启动失败", safeMessage(e), s.force(), s.selectedTargetIds(), s.targets()));
            throw e;
        }
    }

    static List<PendingDocument> buildPendingDocuments(List<NoticeSiteRepository.PushCandidate> candidates,
            List<NoticeSiteRepository.PushRecord> records, boolean force) {
        Map<Long, Map<String, NoticeSiteRepository.PushRecord>> byArticle = new HashMap<>();
        if (records != null) {
            for (NoticeSiteRepository.PushRecord record : records) {
                byArticle.computeIfAbsent(record.articleId(), k -> new HashMap<>()).put(record.labelKey(), record);
            }
        }
        List<PendingDocument> pending = new ArrayList<>();
        if (candidates == null) {
            return pending;
        }
        for (NoticeSiteRepository.PushCandidate candidate : candidates) {
            if (candidate.url() == null || candidate.url().isBlank()) {
                continue;
            }
            List<String> labels = resolveLabels(candidate.aiCategory());
            List<String> keys = labels.stream().map(NoticeArticleAiClassifier::categoryKey).toList();
            String labelKey = String.join(",", keys);
            String labelValue = String.join(",", labels);
            Map<String, NoticeSiteRepository.PushRecord> pushed = byArticle.getOrDefault(candidate.id(), Map.of());
            String publishTime = isoTime(candidate.publishDate(), candidate.lastCrawledAt());
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("url", candidate.url());
            payload.put("title", candidate.title() == null ? "" : candidate.title());
            payload.put("content", candidate.content() == null ? "" : candidate.content());
            payload.put("label", keys);
            payload.put("tag_name", labels);
            payload.put("province", candidate.region() == null ? "" : candidate.region());
            payload.put("last_modified", publishTime);
            payload.put("timestamp", publishTime);
            String hash = contentHash(candidate, labelKey, labelValue, publishTime);
            NoticeSiteRepository.PushRecord existing = pushed.get(labelKey);
            if (!force && existing != null && "SUCCEEDED".equals(existing.status())
                    && hash.equals(existing.contentHash())) {
                continue;
            }
            pending.add(new PendingDocument(candidate.id(), labelKey, labelValue, hash, payload));
        }
        return pending;
    }

    static List<String> resolveLabels(String aiCategory) {
        LinkedHashSet<String> labels = new LinkedHashSet<>();
        if (aiCategory != null) {
            for (String token : aiCategory.split("[,，、;；]")) {
                String trimmed = token.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                String canonical = NoticeArticleAiClassifier.canonicalLabel(trimmed);
                if (canonical != null) {
                    labels.add(canonical);
                }
            }
        }
        if (labels.isEmpty()) {
            labels.add(NoticeArticleAiClassifier.canonicalOrOther(null));
        }
        return new ArrayList<>(labels);
    }

    static String isoTime(LocalDate publishDate, LocalDateTime lastCrawledAt) {
        LocalDateTime local;
        if (publishDate != null && lastCrawledAt != null) {
            local = LocalDateTime.of(publishDate, lastCrawledAt.toLocalTime());
        } else if (publishDate != null) {
            local = publishDate.atStartOfDay();
        } else if (lastCrawledAt != null) {
            local = lastCrawledAt;
        } else {
            local = LocalDateTime.now(MostNoticeCron.ZONE);
        }
        return ISO_UTC.format(local.atZone(MostNoticeCron.ZONE).toInstant());
    }

    private static String contentHash(NoticeSiteRepository.PushCandidate candidate, String key, String label,
            String lastModified) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            String source = String.join("\u001f",
                    candidate.url() == null ? "" : candidate.url(),
                    candidate.title() == null ? "" : candidate.title(),
                    candidate.content() == null ? "" : candidate.content(),
                    key == null ? "" : key,
                    label == null ? "" : label,
                    candidate.region() == null ? "" : candidate.region(),
                    lastModified == null ? "" : lastModified);
            return HexFormat.of().formatHex(digest.digest(source.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("计算推送内容指纹失败: " + e.getMessage(), e);
        }
    }

    private void runPush(List<PreparedTarget> prepared, boolean force, LocalDateTime startedAt,
            String trigger) {
        try {
            List<TargetOutcome> outcomes = new ArrayList<>();
            for (PreparedTarget item : prepared) {
                if (item.documents().isEmpty()) {
                    continue;
                }
                outcomes.add(runTargetPush(item.target(), item.documents(), force, startedAt, trigger));
            }
            LocalDateTime finishedAt = LocalDateTime.now(MostNoticeCron.ZONE);
            RunState state = runState.get();
            Map<Long, TargetRuntime> runtimes = state.targets();
            if (prepared.size() == 1) {
                TargetRuntime runtime = runtimes.get(prepared.get(0).target().id());
                String message = runtime == null ? "推送完成" : runtime.message();
                String error = runtime == null ? null : runtime.error();
                runState.set(new RunState(false, format(startedAt), format(finishedAt),
                        message, error, force, state.selectedTargetIds(), runtimes));
                log.info("公开公示资讯推送结束 trigger={} target={} total={} processed={} succeeded={} failed={} startedAt={} finishedAt={}",
                        trigger, prepared.get(0).target().id(),
                        runtime == null ? 0 : runtime.total(),
                        runtime == null ? 0 : runtime.processed(),
                        runtime == null ? 0 : runtime.succeeded(),
                        runtime == null ? 0 : runtime.failed(),
                        format(startedAt), format(finishedAt));
                return;
            }
            int processed = 0;
            int succeeded = 0;
            int failed = 0;
            boolean aborted = false;
            String lastError = null;
            for (TargetOutcome outcome : outcomes) {
                processed += outcome.processed();
                succeeded += outcome.succeeded();
                failed += outcome.failed();
                aborted |= outcome.aborted();
                if (outcome.error() != null) {
                    lastError = outcome.error();
                }
            }
            String message;
            if (processed == 0) {
                message = "没有待推送内容（全部已推送且内容未变化）";
            } else if (aborted) {
                message = "推送中止：共 " + prepared.size() + " 个目标，已处理 " + processed
                        + " 条（成功 " + succeeded + "，失败 " + failed + "），其余可重新发起推送";
            } else if (failed > 0) {
                message = "推送完成：共 " + prepared.size() + " 个目标，成功 " + succeeded
                        + " 条，失败 " + failed + " 条（失败项可重新发起推送重试）";
            } else {
                message = "推送完成：共 " + prepared.size() + " 个目标，全部成功（共 " + succeeded + " 条文档）";
            }
            runState.set(new RunState(false, format(startedAt), format(finishedAt),
                    message, lastError, force, state.selectedTargetIds(), runtimes));
            log.info("公开公示资讯多目标推送结束 trigger={} targets={} processed={} succeeded={} failed={} aborted={} startedAt={} finishedAt={}",
                    trigger, prepared.size(), processed, succeeded, failed, aborted,
                    format(startedAt), format(finishedAt));
        } catch (Throwable t) {
            String message = "推送任务异常：" + safeMessage(t);
            LocalDateTime finishedAt = LocalDateTime.now(MostNoticeCron.ZONE);
            runState.updateAndGet(s -> {
                Map<Long, TargetRuntime> next = new LinkedHashMap<>(s.targets());
                for (PreparedTarget item : prepared) {
                    TargetRuntime current = next.get(item.target().id());
                    if (current != null && current.running()) {
                        next.put(item.target().id(), new TargetRuntime(false, current.total(),
                                current.processed(), current.succeeded(), current.failed(),
                                current.startedAt(), format(finishedAt), message, message, force));
                    }
                }
                return new RunState(false, format(startedAt), format(finishedAt),
                        message, message, force, s.selectedTargetIds(), Map.copyOf(next));
            });
            log.warn("公开公示资讯推送任务异常 trigger={} targets={}: {}",
                    trigger, prepared.size(), message);
        } finally {
            running.set(false);
        }
    }

    private TargetOutcome runTargetPush(ResolvedTarget target, List<PendingDocument> documents,
            boolean force, LocalDateTime runStartedAt, String trigger) {
        int total = documents.size();
        int batchSize = props.batchSize();
        int processed = 0;
        int succeeded = 0;
        int failed = 0;
        String lastError = null;
        boolean aborted = false;
        int consecutiveFailures = 0;
        log.info("公开公示资讯推送目标开始 trigger={} target={}({}) documents={} batchSize={} force={}",
                trigger, target.name(), target.id(), total, batchSize, force);
        for (int start = 0; start < total; start += batchSize) {
            if (Thread.currentThread().isInterrupted()) {
                aborted = true;
                lastError = "推送被中断";
                break;
            }
            List<PendingDocument> batch = documents.subList(start, Math.min(total, start + batchSize));
            HttpResult result = sendBatch(batch, target.endpointUrl());
            for (PendingDocument doc : batch) {
                repository.upsertPushRecord(target.id(), doc.articleId(), doc.labelKey(), doc.labelValue(),
                        doc.contentHash(), result.ok(), result.ok() ? null : result.error());
                if (result.ok()) {
                    repository.deleteStalePushRecords(target.id(), doc.articleId(), doc.labelKey());
                }
            }
            processed += batch.size();
            if (result.ok()) {
                succeeded += batch.size();
                consecutiveFailures = 0;
                log.info("公开公示资讯推送批次成功 trigger={} target={}({}) processed={}/{} succeeded={} failed={}",
                        trigger, target.name(), target.id(), processed, total, succeeded, failed);
            } else {
                failed += batch.size();
                consecutiveFailures++;
                lastError = result.error();
                log.warn("公开公示资讯推送批次失败 trigger={} target={}({}) processed={}/{}: {}",
                        trigger, target.name(), target.id(), processed, total, result.error());
            }
            String message = "正在推送：已处理 " + processed + "/" + total
                    + " 条（成功 " + succeeded + "，失败 " + failed + "）";
            replaceTargetRuntime(target.id(), new TargetRuntime(true, total, processed, succeeded, failed,
                    format(runStartedAt), null, message, lastError, force));
            if (consecutiveFailures >= MAX_CONSECUTIVE_FAILED_BATCHES) {
                aborted = true;
                break;
            }
        }
        LocalDateTime finishedAt = LocalDateTime.now(MostNoticeCron.ZONE);
        String message;
        if (aborted) {
            message = "推送中止：已处理 " + processed + "/" + total + " 条（成功 "
                    + succeeded + "，失败 " + failed + "），其余可重新发起推送";
        } else if (failed > 0) {
            message = "推送完成：共 " + total + " 条文档，成功 " + succeeded + " 条，失败 "
                    + failed + " 条（失败项可重新发起推送重试）";
        } else {
            message = "推送完成：共 " + total + " 条文档，全部成功";
        }
        replaceTargetRuntime(target.id(), new TargetRuntime(false, total, processed, succeeded, failed,
                format(runStartedAt), format(finishedAt), message, lastError, force));
        log.info("公开公示资讯推送目标结束 trigger={} target={}({}) total={} processed={} succeeded={} failed={} aborted={} finishedAt={}",
                trigger, target.name(), target.id(), total, processed, succeeded, failed, aborted,
                format(finishedAt));
        return new TargetOutcome(processed, succeeded, failed, aborted, lastError);
    }

    private void replaceTargetRuntime(long targetId, TargetRuntime runtime) {
        runState.updateAndGet(s -> {
            Map<Long, TargetRuntime> next = new LinkedHashMap<>(s.targets());
            next.put(targetId, runtime);
            return new RunState(s.running(), s.startedAt(), s.finishedAt(), s.message(), s.error(),
                    s.force(), s.selectedTargetIds(), Map.copyOf(next));
        });
    }

    private HttpResult sendBatch(List<PendingDocument> batch, String targetUrl) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("documents", batch.stream().map(PendingDocument::payload).toList());
        String json;
        try {
            json = MAPPER.writeValueAsString(body);
        } catch (Exception e) {
            return new HttpResult(false, "推送请求序列化失败: " + safeMessage(e));
        }
        String lastError = null;
        for (int attempt = 1; attempt <= props.maxAttempts(); attempt++) {
            try {
                HttpRequest request = HttpRequest.newBuilder(URI.create(targetUrl))
                        .timeout(Duration.ofSeconds(props.timeoutSeconds()))
                        .header("Authorization", "Bearer " + props.token())
                        .header("Content-Type", "application/json")
                        .header("Accept", "application/json")
                        .PUT(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                        .build();
                HttpResponse<String> response = http.send(request,
                        HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                int code = response.statusCode();
                if (code >= 200 && code < 300) {
                    return new HttpResult(true, null);
                }
                String error = "推送端点返回 HTTP " + code;
                String responseBody = response.body();
                if (responseBody != null && !responseBody.isBlank()) {
                    String compact = responseBody.replaceAll("\\s+", " ").trim();
                    error += "：" + (compact.length() > 160 ? compact.substring(0, 160) : compact);
                }
                lastError = error;
                if (code >= 400 && code < 500 && code != 408 && code != 429) {
                    return new HttpResult(false, error);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return new HttpResult(false, "推送被中断");
            } catch (IOException e) {
                lastError = "推送连接失败: " + safeMessage(e);
            } catch (RuntimeException e) {
                lastError = "推送失败: " + safeMessage(e);
            }
            if (attempt < props.maxAttempts() && props.retryDelayMs() > 0) {
                try {
                    Thread.sleep(props.retryDelayMs() * attempt);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return new HttpResult(false, "推送被中断");
                }
            }
        }
        return new HttpResult(false, lastError == null ? "推送失败" : lastError);
    }

    private static TargetRuntime idleRuntime() {
        return new TargetRuntime(false, 0, 0, 0, 0, null, null, "尚未发起推送", null, false);
    }

    private static String format(LocalDateTime time) {
        return time == null ? null : time.format(TS);
    }

    private static String safeMessage(Throwable t) {
        if (t == null) {
            return "未知错误";
        }
        String message = t.getMessage();
        return message == null || message.isBlank() ? t.getClass().getSimpleName() : message;
    }
}
