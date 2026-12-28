package com.inloe.poc.notice;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.inloe.poc.auth.PilotAuthProperties;
import com.inloe.poc.video.VideoModelClient;
import jakarta.annotation.PreDestroy;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

/**
 * 公开公示文章 AI 行业分类：复用平台默认模型服务商（OpenAI 兼容 /chat/completions），
 * 按固定标签体系批量识别并写回 inloe_notice_article.ai_category。
 * 模型不可用或解析失败时保留未识别状态，不阻断爬取任务。
 */
@Component
public class NoticeArticleAiClassifier {

    private static final Logger log = LoggerFactory.getLogger(NoticeArticleAiClassifier.class);
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final ObjectMapper MAPPER = new ObjectMapper();

    public static final List<String> TAXONOMY = List.of(
            "城市更新", "六张网", "地下工程", "航空航天", "海洋工程", "核工业",
            "循环经济", "固废", "好房子", "新能源", "石油化工", "建筑");

    private static final String SYSTEM_PROMPT = """
            你是产业政策与工程建设领域的公告分类助手。请严格从给定标签中选择，只输出合法 JSON，不要解释或复述思考过程。
            """;

    private static final String LABEL_GUIDE = """
            行业标签（可多选；只要标题或摘要与某领域相关，包括相关政策、价格、监管、项目、名单、会议、培训等，就选择对应标签）：
            - 城市更新：城市更新行动、老旧小区/街区改造、城中村改造、城市基础设施更新
            - 六张网：交通网、能源网、水网、信息网、物流网、地下管网等基础设施网络建设
            - 地下工程：地下空间、隧道、管廊、基坑、地下储库等地下工程
            - 航空航天：航空、航天、飞机、卫星、火箭、低空经济等
            - 海洋工程：海洋工程装备、海上风电、船舶与海工、海洋资源开发等
            - 核工业：核电、核能、核燃料、核技术应用等
            - 循环经济：资源循环利用、再生资源、绿色低碳循环发展、节能降碳等
            - 固废：固体废物、建筑垃圾、危险废物、生活垃圾、工业固废的处置与利用
            - 好房子：住房建设、绿色建筑、智能建造、老旧住房改造、宜居房屋等
            - 新能源：光伏、风电、储能、氢能、生物质能、新能源汽车、新能源装备等
            - 石油化工：石油、天然气、成品油、炼化、化工、煤化工等
            - 建筑：建筑施工、建筑材料、工程设计、装配式建筑、房地产业建设等
            """;

    private static final String CLASSIFY_RULE = """
            分类规则：
            1. 每篇文章至少给出 1 个分类，最多 3 个。
            2. 优先复用上面列出的行业标签、清单分类和已新增分类；含义相近时选择已有标签，不要造新词。
            3. 如果所有已有标签都不匹配，请新增 1-2 个简洁的分类名（2-6 个汉字，表示具体行业、技术或主题，如“人工智能”“低空经济”“生物医药”“科技管理”等），禁止使用“其他/综合/未分类/未知/无”等笼统词。
            """;

    private static final int BATCH_SIZE = 12;
    private static final int MAX_EXCERPT_CHARS = 180;
    private static final int WORKERS = 3;
    private static final int MAX_LABEL_CHARS = 12;
    private static final Set<String> REJECTED_LABELS = Set.of(
            "其他", "其它", "未知", "无", "无分类", "未分类", "综合", "其他分类", "其它分类",
            "不确定", "暂无", "全部", "通用", "一般");

    interface ModelCall {
        ModelReply complete(String tenantId, String system, String user);
    }

    record ModelReply(String content, String providerId, String model) {
    }

    public record ClassifyStatus(
            boolean running,
            int total,
            int processed,
            int succeeded,
            int failed,
            String startedAt,
            String finishedAt,
            String providerId,
            String model,
            String error,
            String message,
            boolean force) {
    }

    private record BatchOutcome(int succeeded, int failed, String providerId, String model, String error) {
    }

    private final NoticeSiteRepository repository;
    private final ModelCall modelCall;
    private final String tenantId;
    private final ExecutorService jobExecutor;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicReference<ClassifyStatus> status = new AtomicReference<>(idleStatus());

    @Autowired
    public NoticeArticleAiClassifier(NoticeSiteRepository repository, VideoModelClient modelClient,
            PilotAuthProperties authProperties) {
        this(repository,
                (tenant, system, user) -> {
                    VideoModelClient.Result result = modelClient.complete(tenant, system, user);
                    return new ModelReply(result.content(), result.providerId(), result.model());
                },
                authProperties.bootstrap().tenantId());
    }

    NoticeArticleAiClassifier(NoticeSiteRepository repository, ModelCall modelCall, String tenantId) {
        this.repository = repository;
        this.modelCall = modelCall;
        this.tenantId = tenantId == null || tenantId.isBlank() ? "tenant_001" : tenantId;
        AtomicInteger seq = new AtomicInteger();
        this.jobExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "notice-ai-classifier-job-" + seq.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
    }

    @PreDestroy
    void shutdown() {
        jobExecutor.shutdownNow();
    }

    public ClassifyStatus status() {
        return status.get();
    }

    public static List<String> taxonomy() {
        return TAXONOMY;
    }

    /** 启动全量/待识别文章的后台分类任务；已有任务运行时返回 false。 */
    public boolean startBackfill(boolean force) {
        if (!running.compareAndSet(false, true)) {
            return false;
        }
        try {
            List<NoticeSiteRepository.ArticleClassifyRow> rows =
                    repository.listArticlesForClassify(force, null);
            LocalDateTime startedAt = LocalDateTime.now(MostNoticeCron.ZONE);
            String message = rows.isEmpty()
                    ? "没有待识别的文章"
                    : "已开始 AI 识别分类，共 " + rows.size() + " 篇";
            status.set(new ClassifyStatus(true, rows.size(), 0, 0, 0, format(startedAt), null,
                    null, null, null, message, force));
            jobExecutor.submit(() -> runBackfill(rows, force, startedAt));
            return true;
        } catch (RuntimeException e) {
            running.set(false);
            status.set(idleStatus());
            throw e;
        }
    }

    /** 爬取结束后自动识别该站点尚未分类的文章（失败时由调用方记录告警，不影响抓取结果）。 */
    public int classifyPendingForSite(long siteId) {
        List<NoticeSiteRepository.ArticleClassifyRow> rows =
                repository.listArticlesForClassify(false, siteId);
        if (rows.isEmpty()) {
            return 0;
        }
        int done = 0;
        for (int start = 0; start < rows.size(); start += BATCH_SIZE) {
            List<NoticeSiteRepository.ArticleClassifyRow> batch =
                    rows.subList(start, Math.min(rows.size(), start + BATCH_SIZE));
            BatchOutcome outcome = classifyBatch(batch);
            done += outcome.succeeded();
            if (outcome.error() != null) {
                log.warn("站点 siteId={} AI分类部分失败: {}", siteId, outcome.error());
            }
        }
        return done;
    }

    private void runBackfill(List<NoticeSiteRepository.ArticleClassifyRow> rows, boolean force,
            LocalDateTime startedAt) {
        int total = rows.size();
        AtomicInteger processed = new AtomicInteger();
        AtomicInteger succeeded = new AtomicInteger();
        AtomicInteger failed = new AtomicInteger();
        AtomicReference<String> providerId = new AtomicReference<>();
        AtomicReference<String> model = new AtomicReference<>();
        AtomicReference<String> error = new AtomicReference<>();
        ExecutorService pool = null;
        try {
            if (!rows.isEmpty()) {
                List<List<NoticeSiteRepository.ArticleClassifyRow>> batches = new ArrayList<>();
                for (int i = 0; i < rows.size(); i += BATCH_SIZE) {
                    batches.add(rows.subList(i, Math.min(rows.size(), i + BATCH_SIZE)));
                }
                int workers = Math.min(WORKERS, batches.size());
                pool = Executors.newFixedThreadPool(workers, r -> {
                    Thread t = new Thread(r, "notice-ai-classifier-worker");
                    t.setDaemon(true);
                    return t;
                });
                List<Future<?>> futures = new ArrayList<>();
                for (List<NoticeSiteRepository.ArticleClassifyRow> batch : batches) {
                    futures.add(pool.submit(() -> {
                        BatchOutcome outcome = classifyBatch(batch);
                        processed.addAndGet(outcome.succeeded() + outcome.failed());
                        succeeded.addAndGet(outcome.succeeded());
                        failed.addAndGet(outcome.failed());
                        if (outcome.providerId() != null) {
                            providerId.compareAndSet(null, outcome.providerId());
                        }
                        if (outcome.model() != null) {
                            model.compareAndSet(null, outcome.model());
                        }
                        if (outcome.error() != null) {
                            error.set(outcome.error());
                        }
                        String message = "正在识别：已处理 " + processed.get() + "/" + total
                                + " 篇（成功 " + succeeded.get() + "，失败 " + failed.get() + "）";
                        status.set(new ClassifyStatus(true, total, processed.get(), succeeded.get(),
                                failed.get(), format(startedAt), null, providerId.get(), model.get(),
                                error.get(), message, force));
                    }));
                }
                for (Future<?> future : futures) {
                    try {
                        future.get();
                    } catch (Exception e) {
                        error.compareAndSet(null, safeMessage(e));
                    }
                }
            }
            LocalDateTime finishedAt = LocalDateTime.now(MostNoticeCron.ZONE);
            String message;
            if (total == 0) {
                message = "没有待识别的文章";
            } else if (failed.get() > 0) {
                message = "识别完成：共 " + total + " 篇，成功 " + succeeded.get()
                        + " 篇，失败 " + failed.get() + " 篇（失败文章保持待识别，可重新发起）";
            } else {
                message = "识别完成：共 " + total + " 篇，全部成功";
            }
            status.set(new ClassifyStatus(false, total, processed.get(), succeeded.get(), failed.get(),
                    format(startedAt), format(finishedAt), providerId.get(), model.get(), error.get(),
                    message, force));
            log.info("公开公示文章 AI 分类完成 total={} succeeded={} failed={} provider={} model={}",
                    total, succeeded.get(), failed.get(), providerId.get(), model.get());
        } catch (Throwable t) {
            LocalDateTime finishedAt = LocalDateTime.now(MostNoticeCron.ZONE);
            String message = "识别任务异常：" + safeMessage(t);
            error.set(message);
            status.set(new ClassifyStatus(false, total, processed.get(), succeeded.get(), failed.get(),
                    format(startedAt), format(finishedAt), providerId.get(), model.get(), message,
                    message, force));
            log.warn("公开公示文章 AI 分类任务异常: {}", message);
        } finally {
            if (pool != null) {
                pool.shutdown();
                try {
                    pool.awaitTermination(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            running.set(false);
        }
    }

    private record GroupOutcome(Map<Long, List<String>> parsed, String providerId, String model,
            String error) {
    }

    private record PromptContext(List<String> siteCategories, List<String> existingLabels) {
    }

    private BatchOutcome classifyBatch(List<NoticeSiteRepository.ArticleClassifyRow> batch) {
        PromptContext context = loadPromptContext();
        return classifyBatch(batch, context);
    }

    private BatchOutcome classifyBatch(List<NoticeSiteRepository.ArticleClassifyRow> batch,
            PromptContext context) {
        GroupOutcome group = tryGroup(batch, false, 2, context);
        Map<Long, List<String>> parsed = group.parsed();
        int succeeded = 0;
        int failed = 0;
        List<NoticeSiteRepository.ArticleClassifyRow> missing = new ArrayList<>();
        for (NoticeSiteRepository.ArticleClassifyRow row : batch) {
            List<String> categories = parsed.get(row.id());
            if (categories != null && !categories.isEmpty()) {
                repository.updateArticleClassification(row.id(), String.join(",", categories));
                succeeded++;
            } else {
                missing.add(row);
            }
        }
        String providerId = group.providerId();
        String model = group.model();
        String error = group.error();
        if (missing.isEmpty()) {
            return new BatchOutcome(succeeded, 0, providerId, model, null);
        }
        if (missing.size() > 1 && missing.size() == batch.size()) {
            int mid = missing.size() / 2;
            BatchOutcome left = classifyBatch(missing.subList(0, mid), context);
            BatchOutcome right = classifyBatch(missing.subList(mid, missing.size()), context);
            succeeded += left.succeeded() + right.succeeded();
            failed += left.failed() + right.failed();
            if (providerId == null) {
                providerId = left.providerId() != null ? left.providerId() : right.providerId();
            }
            if (model == null) {
                model = left.model() != null ? left.model() : right.model();
            }
            if (right.error() != null) {
                error = right.error();
            } else if (left.error() != null) {
                error = left.error();
            }
            return new BatchOutcome(succeeded, failed, providerId, model, error);
        }
        for (NoticeSiteRepository.ArticleClassifyRow row : missing) {
            GroupOutcome single = tryGroup(List.of(row), true, 2, context);
            if (providerId == null && single.providerId() != null) {
                providerId = single.providerId();
            }
            if (model == null && single.model() != null) {
                model = single.model();
            }
            List<String> categories = single.parsed().get(row.id());
            if (categories != null && !categories.isEmpty()) {
                repository.updateArticleClassification(row.id(), String.join(",", categories));
                succeeded++;
            } else {
                failed++;
                if (single.error() != null) {
                    error = single.error();
                }
            }
        }
        return new BatchOutcome(succeeded, failed, providerId, model, error);
    }

    private PromptContext loadPromptContext() {
        try {
            return new PromptContext(repository.distinctSiteCategories(),
                    repository.distinctAiCategories());
        } catch (RuntimeException e) {
            log.warn("读取分类候选标签失败，使用基础标签: {}", safeMessage(e));
            return new PromptContext(List.of(), List.of());
        }
    }

    private GroupOutcome tryGroup(List<NoticeSiteRepository.ArticleClassifyRow> batch,
            boolean singleMode, int attempts, PromptContext context) {
        String systemPrompt = buildSystemPrompt();
        String userPrompt = singleMode
                ? buildSingleUserPrompt(batch.get(0), context)
                : buildUserPrompt(batch, context);
        String lastError = null;
        String providerId = null;
        String model = null;
        for (int attempt = 0; attempt < attempts; attempt++) {
            try {
                ModelReply reply = modelCall.complete(tenantId, systemPrompt, userPrompt);
                providerId = reply.providerId();
                model = reply.model();
                Map<Long, List<String>> parsed = parseClassifications(reply.content());
                Set<Long> requested = new LinkedHashSet<>();
                for (NoticeSiteRepository.ArticleClassifyRow row : batch) {
                    requested.add(row.id());
                }
                Map<Long, List<String>> matched = new LinkedHashMap<>();
                for (Map.Entry<Long, List<String>> entry : parsed.entrySet()) {
                    if (requested.contains(entry.getKey())) {
                        matched.put(entry.getKey(), entry.getValue());
                    }
                }
                if (matched.isEmpty()) {
                    throw new IllegalStateException("模型返回结果未包含任何有效的文章 id");
                }
                return new GroupOutcome(matched, providerId, model, null);
            } catch (RuntimeException e) {
                lastError = safeMessage(e);
                if (attempt == 0 && !singleMode) {
                    log.warn("公开公示文章 AI 分类批次失败，准备重试（{} 篇）: {}", batch.size(), lastError);
                }
            }
        }
        return new GroupOutcome(Map.of(), providerId, model, lastError);
    }

    static String buildSingleUserPrompt(NoticeSiteRepository.ArticleClassifyRow row) {
        return buildSingleUserPrompt(row, new PromptContext(List.of(), List.of()));
    }

    private static String buildSingleUserPrompt(NoticeSiteRepository.ArticleClassifyRow row,
            PromptContext context) {
        StringBuilder prompt = new StringBuilder();
        appendLabelSections(prompt, context);
        prompt.append("\n只输出 JSON，不要输出 Markdown 代码块或额外解释。格式：");
        prompt.append("{\"id\":").append(row.id()).append(",\"categories\":[\"新能源\"]}\n");
        prompt.append("标题：").append(safe(row.title())).append('\n');
        String excerpt = compact(row.excerpt());
        if (!excerpt.isEmpty()) {
            prompt.append("摘要：").append(excerpt).append('\n');
        }
        return prompt.toString();
    }

    static String buildSystemPrompt() {
        return SYSTEM_PROMPT;
    }

    static String buildUserPrompt(List<NoticeSiteRepository.ArticleClassifyRow> batch) {
        return buildUserPrompt(batch, new PromptContext(List.of(), List.of()));
    }

    static String buildUserPrompt(List<NoticeSiteRepository.ArticleClassifyRow> batch,
            List<String> siteCategories, List<String> existingLabels) {
        return buildUserPrompt(batch, new PromptContext(siteCategories, existingLabels));
    }

    private static String buildUserPrompt(List<NoticeSiteRepository.ArticleClassifyRow> batch,
            PromptContext context) {
        StringBuilder prompt = new StringBuilder();
        appendLabelSections(prompt, context);
        prompt.append("\n只输出 JSON，不要输出 Markdown 代码块或额外解释。格式：");
        prompt.append("{\"items\":[{\"id\":123,\"categories\":[\"新能源\",\"建筑\"]}]}\n");
        prompt.append("待分类内容：\n");
        for (NoticeSiteRepository.ArticleClassifyRow row : batch) {
            prompt.append('[').append(row.id()).append("] 标题：").append(safe(row.title())).append('\n');
            String excerpt = compact(row.excerpt());
            if (!excerpt.isEmpty()) {
                prompt.append("摘要：").append(excerpt).append('\n');
            }
        }
        return prompt.toString();
    }

    private static void appendLabelSections(StringBuilder prompt, PromptContext context) {
        prompt.append(LABEL_GUIDE);
        if (context != null && context.siteCategories() != null && !context.siteCategories().isEmpty()) {
            prompt.append("\n站点清单分类（可选用）：").append(String.join("、", context.siteCategories())).append('\n');
        }
        if (context != null && context.existingLabels() != null && !context.existingLabels().isEmpty()) {
            prompt.append("已新增分类（可复用）：").append(String.join("、", context.existingLabels())).append('\n');
        }
        prompt.append('\n').append(CLASSIFY_RULE);
    }

    static Map<Long, List<String>> parseClassifications(String content) {
        Map<Long, List<String>> result = new LinkedHashMap<>();
        if (content == null || content.isBlank()) {
            return result;
        }
        String json = extractJson(content);
        if (json == null) {
            throw new IllegalStateException("模型返回内容中没有 JSON");
        }
        JsonNode root;
        try {
            root = MAPPER.readTree(json);
        } catch (Exception e) {
            throw new IllegalStateException("模型返回 JSON 解析失败: " + safeMessage(e));
        }
        JsonNode items = root;
        if (root != null && root.isObject()) {
            JsonNode found = root.get("items");
            if (found == null) {
                found = root.get("results");
            }
            if (found == null) {
                found = root.get("classifications");
            }
            if (found == null) {
                found = root.get("data");
            }
            if (found == null && parseId(root) != null) {
                Long id = parseId(root);
                result.put(id, normalizeCategories(categoryNode(root)));
                return result;
            }
            if (found == null) {
                java.util.Iterator<JsonNode> fields = root.elements();
                while (fields.hasNext()) {
                    JsonNode child = fields.next();
                    if (child != null && child.isObject() && parseId(child) != null) {
                        found = child;
                        break;
                    }
                }
            }
            if (found != null && found.isArray()) {
                items = found;
            } else if (found != null && found.isObject() && parseId(found) != null) {
                Long id = parseId(found);
                result.put(id, normalizeCategories(categoryNode(found)));
                return result;
            } else {
                parseIdKeyedObject(root, result);
                if (!result.isEmpty()) {
                    return result;
                }
                throw new IllegalStateException("模型返回 JSON 缺少 items 数组（顶层键："
                        + fieldNames(root) + "）");
            }
        }
        if (items == null || !items.isArray()) {
            throw new IllegalStateException("模型返回 JSON 缺少 items 数组");
        }
        for (JsonNode item : items) {
            if (!item.isObject()) {
                continue;
            }
            Long id = parseId(item);
            if (id == null) {
                continue;
            }
            List<String> categories = normalizeCategories(categoryNode(item));
            result.put(id, categories);
        }
        return result;
    }

    private static JsonNode categoryNode(JsonNode item) {
        JsonNode raw = item.get("categories");
        if (raw == null) {
            raw = item.get("category");
        }
        if (raw == null) {
            raw = item.get("labels");
        }
        if (raw == null) {
            raw = item.get("label");
        }
        if (raw == null) {
            raw = item.get("tags");
        }
        if (raw == null) {
            raw = item.get("industries");
        }
        if (raw == null) {
            raw = item.get("分类");
        }
        if (raw == null) {
            raw = item.get("行业");
        }
        return raw;
    }

    private static void parseIdKeyedObject(JsonNode root, Map<Long, List<String>> result) {
        java.util.Iterator<Map.Entry<String, JsonNode>> fields = root.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            long id;
            try {
                id = Long.parseLong(entry.getKey().trim());
            } catch (NumberFormatException e) {
                continue;
            }
            JsonNode value = entry.getValue();
            if (value == null || value.isNull()) {
                result.put(id, List.of());
            } else if (value.isObject()) {
                result.put(id, normalizeCategories(categoryNode(value)));
            } else {
                result.put(id, normalizeCategories(value));
            }
        }
    }

    private static String fieldNames(JsonNode node) {
        List<String> names = new ArrayList<>();
        java.util.Iterator<String> fields = node.fieldNames();
        while (fields.hasNext()) {
            names.add(fields.next());
            if (names.size() >= 8) {
                break;
            }
        }
        return String.join(",", names);
    }

    private static Long parseId(JsonNode item) {
        JsonNode node = item.get("id");
        if (node == null) {
            node = item.get("articleId");
        }
        if (node == null) {
            node = item.get("article_id");
        }
        if (node == null) {
            node = item.get("articleID");
        }
        if (node == null) {
            node = item.get("编号");
        }
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isNumber()) {
            return node.asLong();
        }
        String text = node.asText("").trim();
        if (text.isEmpty()) {
            return null;
        }
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static List<String> normalizeCategories(JsonNode raw) {
        if (raw == null || raw.isNull()) {
            return List.of();
        }
        List<String> tokens = new ArrayList<>();
        if (raw.isArray()) {
            for (JsonNode node : raw) {
                if (node != null && !node.isNull()) {
                    tokens.add(node.asText());
                }
            }
        } else if (raw.isTextual()) {
            tokens.add(raw.asText());
        } else {
            tokens.add(raw.asText());
        }
        Set<String> found = new LinkedHashSet<>();
        for (String token : tokens) {
            if (token == null) {
                continue;
            }
            String cleaned = token.trim();
            if (cleaned.isEmpty()) {
                continue;
            }
            for (String part : cleaned.split("[,，、;；/|]")) {
                String label = canonicalLabel(part);
                if (label != null) {
                    found.add(label);
                }
            }
        }
        List<String> ordered = new ArrayList<>();
        for (String label : TAXONOMY) {
            if (found.contains(label)) {
                ordered.add(label);
            }
        }
        for (String label : found) {
            if (!ordered.contains(label)) {
                ordered.add(label);
            }
        }
        return ordered.size() > 4 ? new ArrayList<>(ordered.subList(0, 4)) : ordered;
    }

    static String canonicalLabel(String raw) {
        if (raw == null) {
            return null;
        }
        String text = raw.trim()
                .replaceAll("^[\\[\\]\"'“”‘’`]+", "")
                .replaceAll("[\\[\\]\"'“”‘’`]+$", "")
                .trim();
        if (text.isEmpty()) {
            return null;
        }
        if (TAXONOMY.contains(text)) {
            return text;
        }
        String base = text.replaceAll("(产业|行业|领域|类|相关)$", "").trim();
        if (TAXONOMY.contains(base)) {
            return base;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        String mapped = switch (lower) {
            case "固废处理", "固体废物", "固体废弃物", "固废利用" -> "固废";
            case "石化", "石油化学", "石油化学工业", "炼化", "煤化工" -> "石油化工";
            case "建筑业", "建筑工程", "建筑施工", "建筑材料" -> "建筑";
            case "城市更新行动", "城市更新改造" -> "城市更新";
            case "航空航天产业", "航空", "航天", "低空经济" -> "航空航天";
            case "海洋工程装备", "船舶海工", "海上风电" -> "海洋工程";
            case "核能", "核电", "核燃料", "核技术应用" -> "核工业";
            case "新能源产业", "光伏", "风电", "储能", "氢能" -> "新能源";
            case "循环经济产业", "资源循环利用" -> "循环经济";
            case "好房子建设", "绿色建筑", "智能建造", "宜居房屋" -> "好房子";
            case "地下空间", "地下管网", "管廊", "隧道工程" -> "地下工程";
            case "六网", "基础设施六张网" -> "六张网";
            default -> null;
        };
        if (mapped != null) {
            return mapped;
        }
        if (REJECTED_LABELS.contains(base) || REJECTED_LABELS.contains(text)
                || text.contains("其他") || text.contains("其它")
                || text.contains("未分类") || text.contains("未知")) {
            return null;
        }
        if (text.length() > MAX_LABEL_CHARS || !text.matches("^[\\p{IsHan}A-Za-z0-9]{2,}$")) {
            return null;
        }
        return text;
    }

    private static String extractJson(String raw) {
        String text = raw == null ? "" : raw;
        String thinkClose = "think>";
        int thinkEnd = text.lastIndexOf(thinkClose);
        if (thinkEnd >= 0) {
            text = text.substring(thinkEnd + thinkClose.length());
        }
        int objStart = text.indexOf('{');
        int arrStart = text.indexOf('[');
        int start;
        char open;
        char close;
        if (objStart >= 0 && (arrStart < 0 || objStart < arrStart)) {
            start = objStart;
            open = '{';
            close = '}';
        } else if (arrStart >= 0) {
            start = arrStart;
            open = '[';
            close = ']';
        } else {
            return null;
        }
        int end = text.lastIndexOf(close);
        if (end < start) {
            return null;
        }
        String candidate = text.substring(start, end + 1).trim();
        if (open == '{' && !candidate.endsWith("}")) {
            return null;
        }
        return candidate;
    }

    private static ClassifyStatus idleStatus() {
        return new ClassifyStatus(false, 0, 0, 0, 0, null, null, null, null, null, "尚未发起 AI 识别分类", false);
    }

    private static String compact(String value) {
        if (value == null) {
            return "";
        }
        String text = value.replaceAll("\\s+", " ").trim();
        return text.length() <= MAX_EXCERPT_CHARS ? text : text.substring(0, MAX_EXCERPT_CHARS) + "…";
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }

    private static String format(LocalDateTime time) {
        return time == null ? null : TS.format(time);
    }

    static String safeMessage(Throwable e) {
        Throwable cursor = e;
        while (cursor.getCause() != null && cursor.getCause() != cursor) {
            cursor = cursor.getCause();
        }
        String message = cursor.getMessage();
        if (message == null || message.isBlank()) {
            message = cursor.getClass().getSimpleName();
        }
        return message.length() > 300 ? message.substring(0, 300) + "…" : message;
    }
}
