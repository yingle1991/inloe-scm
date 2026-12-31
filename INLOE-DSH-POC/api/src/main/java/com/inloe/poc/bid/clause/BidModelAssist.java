package com.inloe.poc.bid.clause;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.inloe.poc.bid.BidConstants;
import com.inloe.poc.model.ModelProviderStore;
import com.inloe.poc.token.ModelUsage;
import com.inloe.poc.token.TokenUsageService;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/**
 * 模型消歧（B5-3）：只处理规则未命中、又落在须知/资格/评审章且含义务词/编号/分值的候选块。
 * 模型只能从候选 seq 中挑选、类别必须落在十类枚举内；低置信度一律转 manual_review。
 * 任何通道异常都只记统计并退回纯规则，不影响归口主流程。
 */
@Component
public class BidModelAssist {

    private static final Logger log = LoggerFactory.getLogger(BidModelAssist.class);

    private static final int MAX_TITLE = 120;
    private static final int MAX_BODY = 1200;
    private static final int MAX_PROMPT_TITLE = 80;
    private static final int MAX_PROMPT_BODY = 600;
    private static final int MAX_SAMPLE = 3;
    private static final Set<String> CATEGORIES = Set.copyOf(BidConstants.CATEGORY_CODES);

    private static final String SYSTEM_PROMPT = """
            你是招投标条款归口助手。给定若干“规则引擎未命中”的原文块，请判断哪些块对投标人构成实质要求。
            只输出一个 JSON 数组，元素格式：
            {"seq":<原文块号>,"is_requirement":true|false,"category":"<十类之一>","title":"<不超过40字>","keywords":["原文中的词"],"confidence":0.0-1.0}
            类别只能是：qualification(资格要求), disqualify(废标红线), mandatory(硬性响应), format(格式要求),
            scoring(评分项), drafting(编制要求), technical(技术要求), other(其他归类), manual_review(待人工复核), excluded(排除审查)。
            不是对投标人的要求时 is_requirement 置 false；不确定时 category 用 manual_review 且 confidence 低于 0.6。
            keywords 必须是原文中出现的词，最多 6 个。不要输出解释、不要编造原文没有的条款号。
            """;

    private final ModelProviderStore providers;
    private final ObjectMapper json;
    private final BidAssistProperties props;
    private final ChatClient client;
    private final TokenUsageService tokenUsage;
    private final AtomicLong cooldownUntil = new AtomicLong(0);

    @Autowired
    public BidModelAssist(ModelProviderStore providers, ObjectMapper json, BidAssistProperties props,
            TokenUsageService tokenUsage) {
        this(providers, json, props, httpClient(props), tokenUsage);
    }

    BidModelAssist(ModelProviderStore providers, ObjectMapper json, BidAssistProperties props,
            ChatClient client) {
        this(providers, json, props, client, null);
    }

    BidModelAssist(ModelProviderStore providers, ObjectMapper json, BidAssistProperties props,
            ChatClient client, TokenUsageService tokenUsage) {
        this.providers = providers;
        this.json = json;
        this.props = props;
        this.client = client;
        this.tokenUsage = tokenUsage;
    }

    public record Outcome(List<BidClauseDraft> clauses, Map<String, Object> stats) {
    }

    /** 未接入模型时的统计（单测注入空通道或服务未装配时使用）。 */
    public static Outcome unavailable(List<BidClauseBlock> blocks, String assist) {
        Map<String, Object> stats = baseStats(assist);
        String mode = (String) stats.get("mode");
        if ("off".equals(mode)) {
            return new Outcome(List.of(), stats);
        }
        int candidates = BidClauseClassifier.assistCandidates(blocks).size();
        stats.put("candidates", candidates);
        if (candidates > 0) {
            stats.put("skipped", "Java 侧未接入模型消歧反向通道，规则结果照常返回");
        }
        return new Outcome(List.of(), stats);
    }

    public Outcome assist(String tenantId, List<BidClauseBlock> blocks, String assist) {
        Map<String, Object> stats = baseStats(assist);
        String mode = (String) stats.get("mode");
        if (!props.enabled() || "off".equals(mode)) {
            if (!props.enabled()) {
                stats.put("skipped", "模型消歧通道未启用");
            }
            return new Outcome(List.of(), stats);
        }
        long cooldownLeft = cooldownUntil.get() - System.currentTimeMillis();
        if (cooldownLeft > 0) {
            stats.put("skipped", "模型通道冷却中，剩余 " + ((cooldownLeft + 999) / 1000) + " 秒");
            return new Outcome(List.of(), stats);
        }

        List<BidClauseBlock> all = BidClauseClassifier.assistCandidates(blocks);
        List<BidClauseBlock> candidates = all.subList(0, Math.min(all.size(), props.maxBlocks()));
        stats.put("candidates", candidates.size());
        if (candidates.isEmpty()) {
            return new Outcome(List.of(), stats);
        }

        Optional<ModelProviderStore.Provider> found = providers.activeDefault(tenantId);
        if (found.isEmpty()) {
            stats.put("skipped", "平台未配置默认模型服务商");
            return new Outcome(List.of(), stats);
        }
        ModelProviderStore.Provider provider = found.get();
        String baseUrl = baseUrl(provider);
        if (baseUrl == null) {
            stats.put("skipped", "默认模型服务商未配置 Base URL");
            return new Outcome(List.of(), stats);
        }
        String apiKey;
        try {
            apiKey = providers.decryptKey(provider);
        } catch (RuntimeException e) {
            stats.put("skipped", "默认模型服务商 API Key 不可用");
            stats.put("error", safeMessage(e));
            return new Outcome(List.of(), stats);
        }
        if (apiKey == null || apiKey.isBlank()) {
            stats.put("skipped", "默认模型服务商未配置 API Key");
            return new Outcome(List.of(), stats);
        }
        String model = provider.defaultModel() == null || provider.defaultModel().isBlank()
                ? provider.models().stream().findFirst().orElse(null)
                : provider.defaultModel();
        if (model == null || model.isBlank()) {
            stats.put("skipped", "默认模型服务商未配置模型名");
            return new Outcome(List.of(), stats);
        }
        stats.put("provider", provider.providerId());
        stats.put("model", model);

        Map<Integer, BidClauseBlock> bySeq = new HashMap<>();
        for (BidClauseBlock block : candidates) {
            bySeq.put(block.seq(), block);
        }
        Set<Integer> seen = new LinkedHashSet<>();
        List<BidClauseDraft> accepted = new ArrayList<>();
        List<Map<String, Object>> sample = new ArrayList<>();

        for (List<BidClauseBlock> batch : batches(candidates)) {
            stats.put("batches", (Integer) stats.get("batches") + 1);
            String content;
            try {
                ModelUsage[] captured = {ModelUsage.EMPTY};
                Consumer<ModelUsage> listener = usage -> captured[0] = usage == null ? ModelUsage.EMPTY : usage;
                content = client.complete(new Call(baseUrl, apiKey, model, SYSTEM_PROMPT,
                        userPrompt(batch), props.timeoutSeconds(), listener));
                stats.put("calls", (Integer) stats.get("calls") + 1);
                recordUsage(tenantId, provider.providerId(), model, captured[0]);
            } catch (RuntimeException e) {
                stats.put("error", "模型通道失败：" + safeMessage(e));
                stats.put("skipped", "已退回纯规则，剩余候选未消歧");
                cooldownUntil.set(System.currentTimeMillis() + props.cooldownSeconds() * 1000L);
                break;
            }
            List<JsonNode> items = parseItems(content);
            if (items == null) {
                stats.put("error", "模型输出不是合法 JSON 数组");
                stats.put("skipped", "已退回纯规则，剩余候选未消歧");
                cooldownUntil.set(System.currentTimeMillis() + props.cooldownSeconds() * 1000L);
                break;
            }
            for (JsonNode item : items) {
                int seq = item.path("seq").asInt(-1);
                BidClauseBlock block = bySeq.get(seq);
                if (block == null || !seen.add(seq)) {
                    stats.put("rejected", (Integer) stats.get("rejected") + 1);
                    continue;
                }
                if (!item.path("is_requirement").asBoolean(true)) {
                    stats.put("notRequirement", (Integer) stats.get("notRequirement") + 1);
                    continue;
                }
                String category = item.path("category").asText("").trim();
                if (!CATEGORIES.contains(category)) {
                    stats.put("rejected", (Integer) stats.get("rejected") + 1);
                    continue;
                }
                String text = block.text() == null ? "" : block.text().trim();
                double confidence = clamp(item.path("confidence").asDouble(0.6));
                if (confidence < props.minConfidence()) {
                    category = "manual_review";
                }
                String review = BidClauseClassifier.reviewReason(text, null);
                if (review != null) {
                    category = "manual_review";
                }
                List<String> keywords = keywords(item.path("keywords"), text);
                String ruleRef = "模型消歧（置信 " + String.format(java.util.Locale.ROOT, "%.2f", confidence)
                        + "，待人工复核）" + (review == null ? "" : "；" + review);
                BidClauseDraft draft = new BidClauseDraft(
                        category,
                        null,
                        cut(title(item.path("title").asText(""), text), MAX_TITLE),
                        cut(text, MAX_BODY),
                        nz(block.chapter()),
                        nz(block.section()),
                        block.page(),
                        block.locator(),
                        block.sourceHash(),
                        keywords,
                        true,
                        block.seq(),
                        "llm_assist",
                        ruleRef);
                accepted.add(draft);
                stats.put("accepted", (Integer) stats.get("accepted") + 1);
                if (sample.size() < MAX_SAMPLE) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("seq", seq);
                    row.put("category", category);
                    row.put("title", cut(draft.title(), 40));
                    row.put("locator", block.locator());
                    row.put("confidence", confidence);
                    row.put("ruleRef", ruleRef);
                    sample.add(row);
                }
            }
        }
        stats.put("sample", sample);
        return new Outcome(accepted, stats);
    }

    interface ChatClient {
        String complete(Call call);
    }

    record Call(String baseUrl, String apiKey, String model, String system, String user, int timeoutSeconds,
            Consumer<ModelUsage> usageListener) {
    }

    private void recordUsage(String tenantId, String providerId, String model, ModelUsage usage) {
        if (tokenUsage == null || usage == null || !usage.hasTokens()) {
            return;
        }
        try {
            tokenUsage.recordBackendUsage(tenantId, null, providerId, model,
                    usage.inputTokens(), usage.outputTokens(),
                    usage.cacheReadTokens(), usage.cacheWriteTokens(), usage.reasoningTokens(),
                    UUID.randomUUID().toString());
        } catch (RuntimeException e) {
            log.warn("记录条款消歧模型 token 用量失败：{}", safeMessage(e));
        }
    }

    private static ChatClient httpClient(BidAssistProperties props) {
        return call -> {
            Duration timeout = Duration.ofSeconds(call.timeoutSeconds());
            HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
            JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
            factory.setReadTimeout(timeout);
            RestClient rest = RestClient.builder().requestFactory(factory).build();
            Map<String, Object> body = Map.of(
                    "model", call.model(),
                    "temperature", 0,
                    "max_tokens", 1200,
                    "messages", List.of(
                            Map.of("role", "system", "content", call.system()),
                            Map.of("role", "user", "content", call.user())));
            try {
                Map<?, ?> response = rest.post()
                        .uri(stripTrailingSlash(call.baseUrl()) + "/chat/completions")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + call.apiKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON)
                        .body(body)
                        .retrieve()
                        .body(Map.class);
                if (response == null || !(response.get("choices") instanceof List<?> choices)
                        || choices.isEmpty()
                        || !(choices.get(0) instanceof Map<?, ?> first)
                        || !(first.get("message") instanceof Map<?, ?> message)
                        || message.get("content") == null) {
                    throw new IllegalStateException("模型响应缺少 choices[0].message.content");
                }
                if (call.usageListener() != null) {
                    call.usageListener().accept(ModelUsage.fromResponse(response));
                }
                return String.valueOf(message.get("content"));
            } catch (RestClientResponseException e) {
                throw new IllegalStateException("上游返回 HTTP " + e.getStatusCode().value(), e);
            }
        };
    }

    private List<JsonNode> parseItems(String content) {
        if (content == null || content.isBlank()) {
            return null;
        }
        String value = content.trim();
        if (value.startsWith("```")) {
            int first = value.indexOf('\n');
            int last = value.lastIndexOf("```");
            if (first >= 0 && last > first) {
                value = value.substring(first + 1, last).trim();
            }
        }
        try {
            JsonNode root = json.readTree(value.substring(value.indexOf('['), value.lastIndexOf(']') + 1));
            if (!root.isArray()) {
                return null;
            }
            List<JsonNode> items = new ArrayList<>(root.size());
            root.forEach(items::add);
            return items;
        } catch (Exception e) {
            try {
                JsonNode root = json.readTree(value);
                JsonNode array = root.isArray() ? root : root.path("items");
                if (!array.isArray()) {
                    return null;
                }
                List<JsonNode> items = new ArrayList<>(array.size());
                array.forEach(items::add);
                return items;
            } catch (Exception ignored) {
                return null;
            }
        }
    }

    private List<List<BidClauseBlock>> batches(List<BidClauseBlock> candidates) {
        List<List<BidClauseBlock>> out = new ArrayList<>();
        List<BidClauseBlock> current = new ArrayList<>();
        int chars = 0;
        for (BidClauseBlock block : candidates) {
            int size = promptSize(block);
            if (!current.isEmpty()
                    && (current.size() >= props.batchItems() || chars + size > props.batchChars())) {
                out.add(current);
                current = new ArrayList<>();
                chars = 0;
            }
            current.add(block);
            chars += size;
        }
        if (!current.isEmpty()) {
            out.add(current);
        }
        return out;
    }

    private static int promptSize(BidClauseBlock block) {
        String text = block.text() == null ? "" : block.text();
        return Math.min(text.codePointCount(0, text.length()), MAX_PROMPT_BODY) + 80;
    }

    private static String userPrompt(List<BidClauseBlock> batch) {
        StringBuilder sb = new StringBuilder("候选原文块（seq 为原文块号）：\n");
        for (BidClauseBlock block : batch) {
            String text = block.text() == null ? "" : block.text().trim();
            String context = String.join(" / ", List.of(nz(block.chapter()), nz(block.section())).stream()
                    .filter(s -> !s.isEmpty()).toList());
            sb.append("\nseq=").append(block.seq());
            if (!context.isEmpty()) {
                sb.append(" 章节=").append(cut(context, 60));
            }
            sb.append("\n原文：").append(cut(text, MAX_PROMPT_BODY)).append("\n");
        }
        sb.append("\n请只针对以上 seq 输出 JSON 数组。");
        return sb.toString();
    }

    private static Map<String, Object> baseStats(String assist) {
        String mode = assist == null || assist.isBlank() ? "auto" : assist.trim();
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("mode", mode);
        stats.put("candidates", 0);
        stats.put("batches", 0);
        stats.put("calls", 0);
        stats.put("accepted", 0);
        stats.put("notRequirement", 0);
        stats.put("rejected", 0);
        stats.put("skipped", null);
        stats.put("error", null);
        return stats;
    }

    private static String baseUrl(ModelProviderStore.Provider provider) {
        String baseUrl = provider.baseUrl() == null ? "" : provider.baseUrl().trim();
        if (baseUrl.isEmpty() && ModelProviderStore.PROTOCOL_DEEPSEEK.equals(provider.apiProtocol())) {
            return "https://api.deepseek.com";
        }
        return baseUrl.isEmpty() ? null : baseUrl;
    }

    private static List<String> keywords(JsonNode node, String text) {
        Set<String> out = new LinkedHashSet<>();
        if (node != null && node.isArray()) {
            for (JsonNode item : node) {
                String word = item.asText("").trim();
                if (!word.isEmpty() && text.contains(word)) {
                    out.add(word);
                }
                if (out.size() >= 8) {
                    break;
                }
            }
        }
        return new ArrayList<>(out);
    }

    private static String title(String fromModel, String text) {
        String title = fromModel == null ? "" : fromModel.trim();
        return title.isEmpty() ? text : title;
    }

    private static double clamp(double value) {
        return Math.max(0, Math.min(1, value));
    }

    private static String safeMessage(Throwable e) {
        Throwable cursor = e;
        while (cursor.getCause() != null && cursor.getCause() != cursor) {
            cursor = cursor.getCause();
        }
        String message = cursor.getMessage();
        if (message == null || message.isBlank()) {
            message = cursor.getClass().getSimpleName();
        }
        return cut(message, 200);
    }

    private static String stripTrailingSlash(String baseUrl) {
        return baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }

    private static String nz(String value) {
        return value == null ? "" : value;
    }

    private static String cut(String text, int max) {
        if (text == null) {
            return null;
        }
        if (text.codePointCount(0, text.length()) <= max) {
            return text;
        }
        return text.substring(0, text.offsetByCodePoints(0, max));
    }
}
