package com.inloe.poc.notice;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.inloe.poc.auth.PilotAuthProperties;
import com.inloe.poc.video.VideoModelClient;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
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

    private static final String DEFAULT_CATEGORY_FILE = "notice/ai-categories.json";
    private static final String OTHER_KEY = "ZZ";
    private static final Map<String, String> CATEGORY_BY_KEY = loadCategoryMap();
    private static final Map<String, String> CATEGORY_BY_LABEL = buildLabelMap(CATEGORY_BY_KEY);
    private static final Map<String, String> CATEGORY_KEY_BY_LABEL = buildKeyMap(CATEGORY_BY_KEY);
    private static final Map<String, String> CATEGORY_LABEL_BY_NORMALIZED_KEY =
            buildNormalizedKeyMap(CATEGORY_BY_KEY);
    public static final List<String> TAXONOMY = List.copyOf(CATEGORY_BY_LABEL.keySet());
    private static final String OTHER_CATEGORY = CATEGORY_BY_KEY.get(OTHER_KEY);
    private static final List<String> MANDATORY_LABELS = List.of("发改部门", "工信部门", "科技管理部门");
    private static final Set<String> MANDATORY_LABEL_SET = Set.copyOf(MANDATORY_LABELS);

    private static final Map<String, String> CATEGORY_HINTS = Map.ofEntries(
            Map.entry("发改部门", "发展改革领域的规划计划、投资项目管理、价格管理、产业政策、体制改革、招标投标等"),
            Map.entry("工信部门", "工业和信息化领域的制造业、通信与信息产业、中小企业、数字经济、工业节能与技术改造等"),
            Map.entry("科技管理部门", "科学技术与科技创新领域的科技政策、研发计划、科技成果转化、科技平台与人才、科技合作等"),
            Map.entry("城市更新", "城市更新行动、老旧小区/街区改造、城中村改造、城市基础设施更新"),
            Map.entry("数智化转型", "数字化转型、智能化转型、数智化改造、数字技术与智能化应用、产业数智升级"),
            Map.entry("六张网（水网）", "水网建设、水利基础设施、水资源配置、供水排水、防洪排涝等"),
            Map.entry("六张网（新型电网）", "新型电力系统、电网建设与升级、特高压、配电网、智能电网等"),
            Map.entry("六张网（算力网）", "算力基础设施、数据中心、智算中心、全国一体化算力网等"),
            Map.entry("六张网（新一代通信网）", "5G/6G、通信网络基础设施、光纤宽带、卫星互联网等"),
            Map.entry("六张网（城市地下管网）", "城市地下管线、供排水/燃气/热力管网、综合管廊建设改造等"),
            Map.entry("六张网（物流网）", "物流枢纽、冷链物流、快递网络、多式联运等物流基础设施"),
            Map.entry("地下工程", "地下空间、隧道、基坑、地下储库等地下工程（不含城市地下管网）"),
            Map.entry("循环经济", "资源循环利用、再生资源、绿色低碳循环发展、节能降碳等"),
            Map.entry("固废", "固体废物、建筑垃圾、危险废物、生活垃圾、工业固废的处置与利用"),
            Map.entry("好房子", "住房建设、绿色建筑、智能建造、老旧住房改造、宜居房屋等"),
            Map.entry("新能源", "光伏、风电、储能、氢能、生物质能、新能源汽车、新能源装备等"),
            Map.entry("AI建筑", "AI与智能建造、建筑施工、建筑材料、工程设计、装配式建筑、房地产业建设等"),
            Map.entry("新材料", "新材料领域的先进金属材料、无机非金属材料、高分子材料、复合材料、前沿新材料及产业化应用等"));

    private static final Map<String, String> LEGACY_KEY_LABELS = Map.ofEntries(
            Map.entry("fagai", "发改部门"),
            Map.entry("gongxin", "工信部门"),
            Map.entry("keji", "科技管理部门"),
            Map.entry("digitalintelligence", "数智化转型"),
            Map.entry("sixnetworksa", "六张网（水网）"),
            Map.entry("sixnetworksb", "六张网（新型电网）"),
            Map.entry("sixnetworksc", "六张网（算力网）"),
            Map.entry("sixnetworksd", "六张网（新一代通信网）"),
            Map.entry("sixnetworkse", "六张网（城市地下管网）"),
            Map.entry("sixnetworksf", "六张网（物流网）"),
            Map.entry("carbon", "双碳"),
            Map.entry("waste", "固废"),
            Map.entry("underground", "地下工程"),
            Map.entry("urban", "城市更新"),
            Map.entry("basicscience", "基础科学"),
            Map.entry("housing", "好房子"),
            Map.entry("engineering", "工程科学"),
            Map.entry("aibuilding", "AI建筑"),
            Map.entry("circular", "循环经济"),
            Map.entry("data", "数据要素"),
            Map.entry("energy", "新能源"),
            Map.entry("eco", "生态环保"),
            Map.entry("techadmin", "科技管理"),
            Map.entry("techproject", "科技项目"),
            Map.entry("instrument", "科研仪器"),
            Map.entry("bci", "脑机接口"),
            Map.entry("xiongan", "雄安新区"),
            Map.entry("disruptive", "颠覆性技术"),
            Map.entry("other", "其它"));

    private static final String SYSTEM_PROMPT = """
            你是产业政策与工程建设领域的公告分类助手。请严格从给定标签中选择，只输出合法 JSON，不要解释或复述思考过程。
            """;

    private static final String CLASSIFY_RULE = """
            分类规则：
            1. 每篇文章只能从上面列出的分类标签中选择，禁止新增、改写或输出列表外的标签。
            2. “发改部门、工信部门、科技管理部门”是机构必选标签，只能根据条目给出的“机构重点标签”三选一并排在第一位，禁止输出其他机构必选标签。
            3. 除机构必选标签外，再从其余分类标签中选择至少 1 个、最多 2 个最相关的标签，使总标签数最多 3 个；只要标题或摘要与某分类相关（包括相关政策、价格、监管、项目、名单、会议、培训等），就选择对应标签。
            4. 如果其余分类都不匹配，或无法判断，请使用“%s”。
            5. 若条目未给出“机构重点标签”，按相关性从列表中选择至少 1 个、最多 3 个；都无法匹配时请使用“%s”。
            """;

    private static final int BATCH_SIZE = 12;
    private static final int MAX_EXCERPT_CHARS = 180;
    private static final int WORKERS = 3;
    private static final Set<String> FALLBACK_LABEL_TOKENS = Set.of(
            "其他", "其它", "未知", "无", "无分类", "未分类", "综合", "其他分类", "其它分类",
            "不确定", "暂无", "全部", "通用", "一般", "other", "others", "unknown", "misc",
            "miscellaneous");

    private static Map<String, String> loadCategoryMap() {
        String configured = System.getProperty("inloe.notice.ai-category-file");
        if (configured == null || configured.isBlank()) {
            configured = System.getenv("INLOE_NOTICE_AI_CATEGORY_FILE");
        }
        JsonNode root;
        try {
            if (configured == null || configured.isBlank()) {
                root = readCategoryResource(DEFAULT_CATEGORY_FILE);
            } else if (configured.startsWith("classpath:")) {
                root = readCategoryResource(configured.substring("classpath:".length()));
            } else {
                Path path = configured.startsWith("file:")
                        ? Path.of(URI.create(configured))
                        : Path.of(configured);
                try (InputStream in = Files.newInputStream(path)) {
                    root = MAPPER.readTree(in);
                }
            }
        } catch (Exception e) {
            throw new IllegalStateException("加载AI分类映射文件失败: " + e.getMessage(), e);
        }
        if (root == null || !root.isObject() || root.isEmpty()) {
            throw new IllegalStateException("AI分类映射文件必须是非空 JSON 对象");
        }
        Map<String, String> map = new LinkedHashMap<>();
        Set<String> labels = new HashSet<>();
        java.util.Iterator<Map.Entry<String, JsonNode>> fields = root.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            String key = entry.getKey() == null ? "" : entry.getKey().trim();
            String value = entry.getValue() != null && entry.getValue().isTextual()
                    ? entry.getValue().asText().trim()
                    : "";
            if (key.isEmpty() || value.isEmpty()) {
                throw new IllegalStateException("AI分类映射文件存在空 key/value");
            }
            if (!key.matches("^[A-Za-z0-9][A-Za-z0-9_]*$")) {
                throw new IllegalStateException("AI分类映射文件 key 不合法（仅允许字母、数字、下划线）: " + key);
            }
            String normalizedKey = normalizeKey(key);
            for (String existing : map.keySet()) {
                if (normalizeKey(existing).equals(normalizedKey)) {
                    throw new IllegalStateException("AI分类映射文件存在重复 key: " + key);
                }
            }
            map.put(key, value);
            if (!labels.add(value)) {
                throw new IllegalStateException("AI分类映射文件存在重复分类: " + value);
            }
        }
        if (!map.containsKey(OTHER_KEY)) {
            throw new IllegalStateException("AI分类映射文件缺少其它分类 " + OTHER_KEY);
        }
        return Collections.unmodifiableMap(map);
    }

    private static JsonNode readCategoryResource(String resource) throws IOException {
        String normalized = resource.startsWith("/") ? resource.substring(1) : resource;
        try (InputStream in = NoticeArticleAiClassifier.class.getClassLoader()
                .getResourceAsStream(normalized)) {
            if (in == null) {
                throw new IllegalStateException("找不到AI分类映射资源: " + resource);
            }
            return MAPPER.readTree(in);
        }
    }

    private static Map<String, String> buildLabelMap(Map<String, String> byKey) {
        Map<String, String> byLabel = new LinkedHashMap<>();
        for (String label : byKey.values()) {
            byLabel.put(label, label);
        }
        return Collections.unmodifiableMap(byLabel);
    }

    private static Map<String, String> buildKeyMap(Map<String, String> byKey) {
        Map<String, String> byLabel = new HashMap<>();
        for (Map.Entry<String, String> entry : byKey.entrySet()) {
            byLabel.put(entry.getValue(), entry.getKey());
        }
        return Collections.unmodifiableMap(byLabel);
    }

    private static String normalizeKey(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT)
                .replace("_", "")
                .replace("-", "")
                .replace(" ", "");
    }

    private static Map<String, String> buildNormalizedKeyMap(Map<String, String> byKey) {
        Map<String, String> byNormalizedKey = new HashMap<>();
        for (Map.Entry<String, String> entry : byKey.entrySet()) {
            byNormalizedKey.put(normalizeKey(entry.getKey()), entry.getValue());
        }
        return Collections.unmodifiableMap(byNormalizedKey);
    }

    /** 推送场景：无法识别或空分类统一映射为映射文件 other 对应的标签。 */
    public static String canonicalOrOther(String raw) {
        String canonical = canonicalLabel(raw);
        return canonical == null ? OTHER_CATEGORY : canonical;
    }

    /** 根据分类标签（中文值）获取映射文件中的 key；未知标签返回 other。 */
    public static String categoryKey(String label) {
        String canonical = canonicalOrOther(label);
        return CATEGORY_KEY_BY_LABEL.getOrDefault(canonical, CATEGORY_KEY_BY_LABEL.getOrDefault(OTHER_CATEGORY, OTHER_KEY));
    }

    private static String labelGuide() {
        StringBuilder guide = new StringBuilder("可用分类标签（只能从以下标签中选择，可多选）：\n");
        for (String label : TAXONOMY) {
            guide.append("- ").append(label);
            if (MANDATORY_LABEL_SET.contains(label)) {
                guide.append("：机构必选标签（按机构重点标签三选一，排在第一位）");
            } else if (label.equals(OTHER_CATEGORY)) {
                guide.append("：其余分类都不匹配或无法判断时选择");
            } else if (CATEGORY_HINTS.containsKey(label)) {
                guide.append("：").append(CATEGORY_HINTS.get(label));
            }
            guide.append('\n');
        }
        return guide.toString();
    }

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

    private BatchOutcome classifyBatch(List<NoticeSiteRepository.ArticleClassifyRow> batch) {
        GroupOutcome group = tryGroup(batch, false, 2);
        Map<Long, List<String>> parsed = group.parsed();
        int succeeded = 0;
        int failed = 0;
        List<NoticeSiteRepository.ArticleClassifyRow> missing = new ArrayList<>();
        for (NoticeSiteRepository.ArticleClassifyRow row : batch) {
            List<String> categories = parsed.get(row.id());
            if (categories != null && !categories.isEmpty()) {
                categories = mergeWithPriority(priorityLabel(row), categories);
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
            BatchOutcome left = classifyBatch(missing.subList(0, mid));
            BatchOutcome right = classifyBatch(missing.subList(mid, missing.size()));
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
            GroupOutcome single = tryGroup(List.of(row), true, 2);
            if (providerId == null && single.providerId() != null) {
                providerId = single.providerId();
            }
            if (model == null && single.model() != null) {
                model = single.model();
            }
            List<String> categories = single.parsed().get(row.id());
            if (categories != null && !categories.isEmpty()) {
                categories = mergeWithPriority(priorityLabel(row), categories);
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

    private GroupOutcome tryGroup(List<NoticeSiteRepository.ArticleClassifyRow> batch,
            boolean singleMode, int attempts) {
        String systemPrompt = buildSystemPrompt();
        String userPrompt = singleMode
                ? buildSingleUserPrompt(batch.get(0))
                : buildUserPrompt(batch);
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
        StringBuilder prompt = new StringBuilder();
        appendLabelSections(prompt);
        prompt.append("\n只输出 JSON，不要输出 Markdown 代码块或额外解释。格式：");
        prompt.append("{\"id\":").append(row.id()).append(",\"categories\":[\"科技管理部门\",\"新能源\"]}\n");
        prompt.append("标题：").append(safe(row.title())).append('\n');
        String priority = priorityLabel(row);
        if (priority != null) {
            prompt.append("机构重点标签：").append(priority)
                    .append("（必选并排在第一位，再从其余分类中补选 1-2 个）\n");
        }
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
        StringBuilder prompt = new StringBuilder();
        appendLabelSections(prompt);
        prompt.append("\n只输出 JSON，不要输出 Markdown 代码块或额外解释。格式：");
        prompt.append("{\"items\":[{\"id\":123,\"categories\":[\"科技管理部门\",\"新能源\",\"AI建筑\"]}]}\n");
        prompt.append("待分类内容：\n");
        for (NoticeSiteRepository.ArticleClassifyRow row : batch) {
            prompt.append('[').append(row.id()).append("] 标题：").append(safe(row.title()));
            String priority = priorityLabel(row);
            if (priority != null) {
                prompt.append("（机构重点标签：").append(priority).append("）");
            }
            prompt.append('\n');
            String excerpt = compact(row.excerpt());
            if (!excerpt.isEmpty()) {
                prompt.append("摘要：").append(excerpt).append('\n');
            }
        }
        return prompt.toString();
    }

    static String priorityLabel(NoticeSiteRepository.ArticleClassifyRow row) {
        if (row == null) {
            return null;
        }
        return priorityLabel(row.siteCategory(), row.institution(), row.source());
    }

    static String priorityLabel(String siteCategory, String institution, String source) {
        String label = priorityLabelFromText(siteCategory);
        if (label != null) {
            return label;
        }
        label = priorityLabelFromText(institution);
        if (label != null) {
            return label;
        }
        return priorityLabelFromText(source);
    }

    private static String priorityLabelFromText(String value) {
        String text = safe(value);
        if (text.isBlank()) {
            return null;
        }
        if (text.contains("工业和信息化") || text.contains("经济和信息化") || text.contains("工信")) {
            return "工信部门";
        }
        if (text.contains("发展改革") || text.contains("发展和改革") || text.contains("发改委")
                || text.contains("发改局") || text.contains("发改厅") || text.contains("发改部门")) {
            return "发改部门";
        }
        if (text.contains("科学技术") || text.contains("科技创新") || text.contains("科技部")
                || text.contains("科技厅") || text.contains("科技局") || text.contains("科委")
                || text.contains("科技管理部门")) {
            return "科技管理部门";
        }
        return null;
    }

    static List<String> mergeWithPriority(String priorityLabel, List<String> categories) {
        LinkedHashSet<String> merged = new LinkedHashSet<>();
        boolean hasPriority = priorityLabel != null && TAXONOMY.contains(priorityLabel);
        if (hasPriority) {
            merged.add(priorityLabel);
        }
        LinkedHashSet<String> optional = new LinkedHashSet<>();
        if (categories != null) {
            for (String category : categories) {
                if (category == null || category.isBlank() || OTHER_CATEGORY.equals(category)) {
                    continue;
                }
                if (hasPriority && MANDATORY_LABEL_SET.contains(category)) {
                    continue;
                }
                optional.add(category);
            }
        }
        for (String label : optional) {
            if (merged.size() >= 3) {
                break;
            }
            merged.add(label);
        }
        if (hasPriority && merged.size() < 2) {
            merged.add(OTHER_CATEGORY);
        } else if (merged.isEmpty()) {
            merged.add(OTHER_CATEGORY);
        }
        return new ArrayList<>(merged);
    }

    private static void appendLabelSections(StringBuilder prompt) {
        prompt.append(labelGuide());
        prompt.append('\n').append(CLASSIFY_RULE.formatted(OTHER_CATEGORY, OTHER_CATEGORY));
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
                result.put(id, List.of(OTHER_CATEGORY));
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
            return List.of(OTHER_CATEGORY);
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
            if (!label.equals(OTHER_CATEGORY) && found.contains(label)) {
                ordered.add(label);
            }
        }
        if (ordered.isEmpty()) {
            return List.of(OTHER_CATEGORY);
        }
        return ordered;
    }

    public static String canonicalLabel(String raw) {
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
        String exact = CATEGORY_BY_LABEL.get(text);
        if (exact != null) {
            return exact;
        }
        String byKey = CATEGORY_LABEL_BY_NORMALIZED_KEY.get(normalizeKey(text));
        if (byKey != null) {
            return byKey;
        }
        String normalized = normalizeKey(text);
        String legacy = LEGACY_KEY_LABELS.get(normalized);
        if (legacy != null && CATEGORY_BY_LABEL.containsKey(legacy)) {
            return legacy;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        String mapped = switch (lower) {
            case "发改", "发改委", "发展改革", "发展和改革", "国家发展和改革委员会", "国家发展改革委" -> "发改部门";
            case "工信", "工业和信息化部" -> "工信部门";
            case "科技", "科学技术", "科学技术部", "科技部" -> "科技管理部门";
            case "新材料产业" -> "新材料";
            case "固废处理", "固体废物", "固体废弃物", "固废利用" -> "固废";
            case "建筑", "建筑业", "建筑工程", "建筑施工", "建筑材料", "ai建筑" -> "AI建筑";
            case "城市更新行动", "城市更新改造" -> "城市更新";
            case "新能源产业", "光伏", "风电", "储能", "氢能" -> "新能源";
            case "循环经济产业", "资源循环利用" -> "循环经济";
            case "好房子建设", "绿色建筑", "智能建造", "宜居房屋" -> "好房子";
            case "地下空间", "管廊", "隧道工程" -> "地下工程";
            case "数智化", "数字化转型", "智能化转型", "数智转型", "数字智能化转型" -> "数智化转型";
            case "水网", "六张网(水网)" -> "六张网（水网）";
            case "新型电网", "新型电力系统", "六张网(新型电网)" -> "六张网（新型电网）";
            case "算力网", "六张网(算力网)" -> "六张网（算力网）";
            case "新一代通信网", "通信网", "六张网(新一代通信网)" -> "六张网（新一代通信网）";
            case "地下管网", "城市地下管网", "六张网(城市地下管网)" -> "六张网（城市地下管网）";
            case "物流网", "六张网(物流网)" -> "六张网（物流网）";
            default -> null;
        };
        if (mapped != null && CATEGORY_BY_LABEL.containsKey(mapped)) {
            return mapped;
        }
        if (FALLBACK_LABEL_TOKENS.contains(text) || FALLBACK_LABEL_TOKENS.contains(lower)) {
            return OTHER_CATEGORY;
        }
        return null;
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
