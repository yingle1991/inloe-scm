package com.inloe.poc.issuer.semantic;

import java.util.ArrayList;
import java.util.List;

/**
 * 模型调用计量（看板 #76）：一次审查一个实例，主判定与双模型复核
 * 每次真实调用（含失败与重试）逐条记录，落库 issuer_model_call，
 * 汇总进覆盖声明。token 用量端点返回 usage 才记，不返回明示无
 * （null），不估算冒充实测。
 */
public final class ModelCallMeter {

    /** 单次调用记录：kind=primary/review，attempt 从 1 起含拆批重试序号。 */
    public record Entry(
            int seq,
            String kind,
            String groupLabel,
            String ruleCodes,
            int attempt,
            boolean success,
            long durationMs,
            Integer promptTokens,
            Integer completionTokens,
            Integer totalTokens,
            String error) {
    }

    /** 汇总口径：总调用/成功/失败/重试次数/总耗时/token 合计（无 usage 时为 null）。 */
    public record Summary(
            int totalCalls,
            int successCalls,
            int failedCalls,
            int retryCalls,
            long totalDurationMs,
            Integer promptTokens,
            Integer completionTokens,
            Integer totalTokens,
            boolean usageReported) {
    }

    private final List<Entry> entries = new ArrayList<>();

    public synchronized void record(String kind, String groupLabel, String ruleCodes,
            int attempt, boolean success, long durationMs,
            SemanticModelClient.Completion completion, String error) {
        entries.add(new Entry(entries.size() + 1, kind, groupLabel, ruleCodes, attempt,
                success, durationMs,
                completion == null ? null : completion.promptTokens(),
                completion == null ? null : completion.completionTokens(),
                completion == null ? null : completion.totalTokens(),
                error));
    }

    public synchronized List<Entry> entries() {
        return List.copyOf(entries);
    }

    public synchronized Summary summary() {
        int success = 0;
        int retry = 0;
        long duration = 0;
        long prompt = 0;
        long completionTokens = 0;
        long total = 0;
        boolean usage = false;
        for (Entry e : entries) {
            if (e.success()) {
                success++;
            }
            if (e.attempt() > 1) {
                retry++;
            }
            duration += e.durationMs();
            if (e.totalTokens() != null || e.promptTokens() != null
                    || e.completionTokens() != null) {
                usage = true;
                prompt += e.promptTokens() == null ? 0 : e.promptTokens();
                completionTokens += e.completionTokens() == null ? 0 : e.completionTokens();
                total += e.totalTokens() == null
                        ? (e.promptTokens() == null ? 0 : e.promptTokens())
                                + (e.completionTokens() == null ? 0 : e.completionTokens())
                        : e.totalTokens();
            }
        }
        return new Summary(entries.size(), success, entries.size() - success, retry,
                duration,
                usage ? (int) prompt : null,
                usage ? (int) completionTokens : null,
                usage ? (int) total : null,
                usage);
    }

    /** 覆盖声明/导出用一句话汇总，口径明示。 */
    public String summaryLine() {
        Summary s = summary();
        if (s.totalCalls() == 0) {
            return "本轮模型调用 0 次（预筛未召回/未启用/mock，不产生真实调用）";
        }
        String tokens = s.usageReported()
                ? "token 输入 " + s.promptTokens() + " / 输出 " + s.completionTokens()
                        + " / 合计 " + s.totalTokens() + "（端点 usage 实测）"
                : "token 用量端点未返回 usage，明示无（不估算）";
        return "本轮模型调用 " + s.totalCalls() + " 次（成功 " + s.successCalls()
                + "、失败 " + s.failedCalls() + "、含拆批重试 " + s.retryCalls()
                + " 次），调用总耗时 " + s.totalDurationMs() + "ms，" + tokens;
    }
}
