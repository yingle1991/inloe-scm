package com.inloe.poc.issuer.semantic;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 真实模型语义判定：关键词预筛 + 按组打包批量调用（见 SemanticBatchPlanner），
 * 避免 24 条主规则 × 每段逐条调用。judgeAll 一次规划全部批次，
 * 每批一次调用判定同组全部主规则；judge 单条只召回命中本条关键词的片段。
 *
 * <p>失败口径（#76 拆批重试）：整批调用失败不再整组直接未判定，先拆批重试——
 * 文本多片段拆两半、单片段多规则拆规则、单条单段原样重试一次，
 * 单个原始批次调用上限 {@link #MAX_CALLS_PER_BATCH} 次、拆分深度上限
 * {@link #MAX_SPLIT_DEPTH}。重试后仍失败的组整组记未判定（不用部分批次
 * 结果冒充已判定），原因明示尝试次数与最后错误（超时/HTTP/解析），
 * 其他组不受影响；无可用片段整表记未判定；预筛无候选片段的组不调用，
 * 记已判定无疑似并在 message 明示预筛口径。每次调用（含失败重试）
 * 记入 {@link ModelCallMeter} 计量。
 */
public final class ModelSemanticJudge implements SemanticJudge {

    public static final String SOURCE = "model";

    /** 单个原始批次（含拆批重试）调用上限，防失败时无界刷调用。 */
    public static final int MAX_CALLS_PER_BATCH = 7;

    /** 拆批递归深度上限。 */
    public static final int MAX_SPLIT_DEPTH = 2;

    private final SemanticModelClient client;
    private final DualModelReviewer reviewer;
    private final ModelCallMeter meter;

    public ModelSemanticJudge(SemanticModelClient client) {
        this(client, null, null);
    }

    public ModelSemanticJudge(SemanticModelClient client, DualModelReviewer reviewer) {
        this(client, reviewer, null);
    }

    public ModelSemanticJudge(SemanticModelClient client, DualModelReviewer reviewer,
            ModelCallMeter meter) {
        this.client = client;
        this.reviewer = reviewer;
        this.meter = meter == null ? new ModelCallMeter() : meter;
    }

    public ModelCallMeter meter() {
        return meter;
    }

    private List<SemanticFinding> review(SemanticRule rule, List<SemanticFinding> f) {
        return reviewer == null ? f : reviewer.review(rule, f);
    }

    @Override
    public SemanticJudgeResult judge(SemanticRule rule, List<String> segments) {
        SemanticJudgeResult nonPrimary = SemanticJudge.nonPrimaryResult(rule, SOURCE);
        if (nonPrimary != null) {
            return nonPrimary;
        }
        if (client == null) {
            return SemanticJudgeResult.unjudged(rule, "真实模型未接入，记未判定", SOURCE);
        }
        if (noUsableSegments(segments)) {
            return SemanticJudgeResult.unjudged(rule, "无可用文档片段，记未判定", SOURCE);
        }
        List<SemanticBatchPlanner.Batch> batches =
                SemanticBatchPlanner.planSingle(rule, segments);
        if (batches.isEmpty()) {
            return prescreenMiss(rule);
        }
        Map<String, SemanticFinding> byEvidence = new LinkedHashMap<>();
        for (SemanticBatchPlanner.Batch batch : batches) {
            List<SemanticFinding> findings;
            try {
                findings = callBatchResilient(batch);
            } catch (BatchFailure e) {
                return SemanticJudgeResult.unjudged(rule, e.getMessage(), SOURCE);
            }
            for (SemanticFinding f : findings) {
                byEvidence.putIfAbsent(f.evidenceQuote(), f);
            }
        }
        return SemanticJudgeResult.judged(rule, review(rule, new ArrayList<>(byEvidence.values())), SOURCE);
    }

    @Override
    public List<SemanticJudgeResult> judgeAll(List<String> segments) {
        Map<String, SemanticJudgeResult> primary = new LinkedHashMap<>();
        if (client == null || noUsableSegments(segments)) {
            String reason = client == null
                    ? "真实模型未接入，记未判定" : "无可用文档片段，记未判定";
            for (SemanticRule rule : SemanticRule.primaryRules()) {
                primary.put(rule.code(), SemanticJudgeResult.unjudged(rule, reason, SOURCE));
            }
            return SemanticJudge.assembleAll(primary);
        }

        SemanticBatchPlanner.Plan plan = SemanticBatchPlanner.planAll(segments);
        // 组 -> 规则编码 -> 证据去重后的疑似；组重试后仍失败则整组未判定
        Map<SemanticRule.Group, Map<String, Map<String, SemanticFinding>>> byGroup =
                new LinkedHashMap<>();
        Map<SemanticRule.Group, String> groupFailure = new LinkedHashMap<>();
        for (SemanticBatchPlanner.Batch batch : plan.batches()) {
            if (groupFailure.containsKey(batch.group())) {
                continue; // 该组重试后已失败，不再浪费调用
            }
            List<SemanticFinding> findings;
            try {
                findings = callBatchResilient(batch);
            } catch (BatchFailure e) {
                groupFailure.put(batch.group(), e.getMessage());
                continue;
            }
            Map<String, Map<String, SemanticFinding>> byRule =
                    byGroup.computeIfAbsent(batch.group(), g -> new LinkedHashMap<>());
            for (SemanticFinding f : findings) {
                byRule.computeIfAbsent(f.ruleCode(), c -> new LinkedHashMap<>())
                        .putIfAbsent(f.evidenceQuote(), f);
            }
        }

        for (SemanticRule rule : SemanticRule.primaryRules()) {
            if (plan.skippedGroups().contains(rule.group())) {
                primary.put(rule.code(), prescreenMiss(rule));
            } else if (groupFailure.containsKey(rule.group())) {
                primary.put(rule.code(), SemanticJudgeResult.unjudged(
                        rule, groupFailure.get(rule.group()), SOURCE));
            } else {
                Map<String, SemanticFinding> findings = byGroup
                        .getOrDefault(rule.group(), Map.of())
                        .getOrDefault(rule.code(), Map.of());
                primary.put(rule.code(), SemanticJudgeResult.judged(
                        rule, review(rule, new ArrayList<>(findings.values())), SOURCE));
            }
        }
        return SemanticJudge.assembleAll(primary);
    }

    /** 拆批重试入口：计数器在原始批次内共享，上限明示。 */
    private List<SemanticFinding> callBatchResilient(SemanticBatchPlanner.Batch batch)
            throws BatchFailure {
        int[] calls = {0};
        return callSplit(batch, 0, false, calls);
    }

    private List<SemanticFinding> callSplit(SemanticBatchPlanner.Batch batch, int depth,
            boolean plainRetried, int[] calls) throws BatchFailure {
        try {
            return callOnce(batch, ++calls[0]);
        } catch (Exception e) {
            if (calls[0] >= MAX_CALLS_PER_BATCH) {
                throw new BatchFailure(calls[0], e);
            }
            List<SemanticBatchPlanner.Batch> parts = split(batch, depth);
            if (!parts.isEmpty()) {
                List<SemanticFinding> out = new ArrayList<>();
                for (SemanticBatchPlanner.Batch part : parts) {
                    out.addAll(callSplit(part, depth + 1, plainRetried, calls));
                }
                return out;
            }
            if (!plainRetried) {
                pause();
                return callSplit(batch, depth, true, calls);
            }
            throw new BatchFailure(calls[0], e);
        }
    }

    /** 拆分策略：多片段先拆文本两半；单片段多规则拆规则两半；否则不可拆。 */
    private static List<SemanticBatchPlanner.Batch> split(
            SemanticBatchPlanner.Batch batch, int depth) {
        if (depth >= MAX_SPLIT_DEPTH) {
            return List.of();
        }
        String[] segments = batch.text().split(
                java.util.regex.Pattern.quote(SemanticBatchPlanner.SEGMENT_SEPARATOR), -1);
        if (segments.length > 1) {
            int mid = segments.length / 2;
            return List.of(
                    new SemanticBatchPlanner.Batch(batch.group(), batch.rules(),
                            String.join(SemanticBatchPlanner.SEGMENT_SEPARATOR,
                                    java.util.Arrays.copyOfRange(segments, 0, mid))),
                    new SemanticBatchPlanner.Batch(batch.group(), batch.rules(),
                            String.join(SemanticBatchPlanner.SEGMENT_SEPARATOR,
                                    java.util.Arrays.copyOfRange(segments, mid, segments.length))));
        }
        if (batch.rules().size() > 1) {
            int mid = batch.rules().size() / 2;
            return List.of(
                    new SemanticBatchPlanner.Batch(batch.group(),
                            batch.rules().subList(0, mid), batch.text()),
                    new SemanticBatchPlanner.Batch(batch.group(),
                            batch.rules().subList(mid, batch.rules().size()), batch.text()));
        }
        return List.of();
    }

    private List<SemanticFinding> callOnce(SemanticBatchPlanner.Batch batch, int attempt)
            throws Exception {
        if (attempt > 1) {
            pause();
        }
        long start = System.nanoTime();
        String ruleCodes = String.join(",", batch.rules().stream()
                .map(SemanticRule::code).toList());
        try {
            SemanticModelClient.Completion completion = client.completeWithUsage(
                    SemanticPrompts.buildBatch(batch.rules(), batch.text()));
            List<SemanticFinding> findings = SemanticResponseParser.parseBatch(
                    completion.content(), batch.rules(), batch.text());
            meter.record("primary", batch.group().label(), ruleCodes, attempt, true,
                    elapsedMs(start), completion, null);
            return findings;
        } catch (Exception e) {
            meter.record("primary", batch.group().label(), ruleCodes, attempt, false,
                    elapsedMs(start), null, describe(e));
            throw e;
        }
    }

    private static long elapsedMs(long startNanos) {
        return Math.max(0, (System.nanoTime() - startNanos) / 1_000_000);
    }

    private static void pause() {
        try {
            Thread.sleep(120);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static SemanticJudgeResult prescreenMiss(SemanticRule rule) {
        return SemanticJudgeResult.judged(rule, List.of(), SOURCE,
                "关键词预筛未召回相关片段，未送模型判定（预筛口径：仅表示未命中预筛词，"
                        + "不作合规定性；召回率待真实样本回测）");
    }

    static String describe(Exception e) {
        String msg = String.valueOf(e.getMessage());
        if (msg.length() > 200) {
            msg = msg.substring(0, 200);
        }
        return e.getClass().getSimpleName() + ": " + msg;
    }

    private static boolean noUsableSegments(List<String> segments) {
        return segments == null
                || segments.stream().allMatch(s -> s == null || s.isBlank());
    }

    /** 重试上限内仍失败：原因明示尝试次数与最后错误，不静默未判定。 */
    static final class BatchFailure extends Exception {
        BatchFailure(int attempts, Exception last) {
            super("模型调用失败，拆批重试 " + attempts + " 次后仍失败，记未判定（最后错误 "
                    + describe(last) + "；上限单批 " + MAX_CALLS_PER_BATCH
                    + " 次/拆分深度 " + MAX_SPLIT_DEPTH + "，部分结果不冒充已判定）");
        }
    }
}
