package com.inloe.poc.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;

class EventDescriptionsTest {

    @Test
    void translatesStateChangesWithChineseStates() {
        assertEquals("状态变更", EventDescriptions.label("TASK_STATE_CHANGED"));
        assertEquals("任务创建：已创建",
                EventDescriptions.detail("TASK_STATE_CHANGED", Map.of("to", "CREATED")));
        assertEquals("已创建 → 已授权",
                EventDescriptions.detail("TASK_STATE_CHANGED", Map.of("from", "CREATED", "to", "AUTHORIZED")));
    }

    @Test
    void translatesToolAndApprovalEvents() {
        assertEquals("查询项目信息（T1）", EventDescriptions.detail("TOOL_CALL_STARTED",
                Map.of("toolName", "inloe_project_query", "toolLevel", "T1")));
        assertEquals("提交分析结果 · 成功 · 144ms", EventDescriptions.detail("TOOL_CALL_ENDED",
                Map.of("toolName", "inloe_result_submit", "ok", true, "durationMs", 144)));
        assertEquals("提交分析结果（T3） 需人工审批", EventDescriptions.detail("APPROVAL_REQUIRED",
                Map.of("tool", "inloe_result_submit", "level", "T3")));
        assertEquals("审批通过", EventDescriptions.detail("APPROVAL_RESOLVED",
                Map.of("decision", "approve")));
        assertEquals("审批驳回：材料不足", EventDescriptions.detail("APPROVAL_RESOLVED",
                Map.of("decision", "reject", "reason", "材料不足")));
    }

    @Test
    void translatesAgentSteps() {
        assertEquals("第 1 轮推理开始",
                EventDescriptions.detail("AGENT_STEP_STARTED", Map.of("data", Map.of("turn", 1))));
        assertEquals("第 1 轮推理结束", EventDescriptions.detail("AGENT_STEP_ENDED",
                Map.of("dshType", "turn/end", "data", Map.of("turn", 1))));
        assertEquals("会话已启动", EventDescriptions.detail("AGENT_STEP_STARTED",
                Map.of("step", "session.status", "status", "running")));
        assertEquals("运行时已挂载", EventDescriptions.detail("AGENT_STEP_STARTED",
                Map.of("step", "runtime-attached")));
        assertEquals("模型服务临时不可用，自动重试（第 2 次）",
                EventDescriptions.detail("AGENT_STEP_STARTED", Map.of("step", "retry", "retry", 2)));
    }

    @Test
    void enrichesAgentStepsWithModelTimingAndTools() {
        assertEquals("第 3 轮推理开始（自动重试续跑）", EventDescriptions.detail("AGENT_STEP_STARTED",
                Map.of("data", Map.of("turn", 3), "note", "auto-retry")));
        assertEquals("第 3 轮推理开始 · 88api/deepseek-v4-flash", EventDescriptions.detail("AGENT_STEP_STARTED",
                Map.of("data", Map.of("turn", 3), "provider", "88api", "model", "deepseek-v4-flash")));
        assertEquals("第 2 轮推理结束 · 用时 113.4s · 工具 2 次", EventDescriptions.detail("AGENT_STEP_ENDED",
                Map.of("dshType", "turn/end", "data", Map.of("turn", 2), "durationMs", 113400, "toolCalls", 2)));
        assertEquals("第 2 轮推理结束 · 上游错误：Service temporarily unavailable", EventDescriptions.detail("AGENT_STEP_ENDED",
                Map.of("dshType", "turn/end", "data", Map.of("turn", 2, "reason", Map.of(
                        "kind", "error", "error", Map.of("message", "Service temporarily unavailable"))))));
        assertEquals("会话已启动 · 88api/deepseek-v4-flash · PID 4321", EventDescriptions.detail("AGENT_STEP_STARTED",
                Map.of("step", "session.status", "status", "running",
                        "provider", "88api", "model", "deepseek-v4-flash", "pid", 4321)));
        assertEquals("会话空闲待命", EventDescriptions.detail("AGENT_STEP_STARTED",
                Map.of("step", "session.status", "status", "idle")));
    }

    @Test
    void retryDetailsIncludeUpstreamModelAndDelay() {
        String detail = EventDescriptions.detail("AGENT_STEP_STARTED", Map.of(
                "step", "retry", "retry", 2, "maxRetries", 2, "delayMs", 20000,
                "provider", "88api", "model", "deepseek-v4-flash",
                "error", "Service temporarily unavailable. Please check your API key or contact support. Model: deepseek-v4-flash-0731."));
        assertTrue(detail.contains("第 2/2 次"));
        assertTrue(detail.contains("20s 后续跑"));
        assertTrue(detail.contains("88api/deepseek-v4-flash"));
        assertTrue(detail.contains("上游：Service temporarily unavailable"));
    }

    @Test
    void specializesStepLabels() {
        assertEquals("自动重试",
                EventDescriptions.label("AGENT_STEP_STARTED", Map.of("step", "retry")));
        assertEquals("推理开始",
                EventDescriptions.label("AGENT_STEP_STARTED", Map.of("data", Map.of("turn", 1))));
        assertEquals("推理结束",
                EventDescriptions.label("AGENT_STEP_ENDED", Map.of("dshType", "turn/end")));
        assertEquals("会话状态",
                EventDescriptions.label("AGENT_STEP_STARTED", Map.of("step", "session.status", "status", "running")));
        assertEquals("调用工具", EventDescriptions.label("TOOL_CALL_STARTED", Map.of()));
    }

    @Test
    void translatesSalvageAndTruncatedRetry() {
        assertEquals("结果修复",
                EventDescriptions.label("AGENT_STEP_STARTED", Map.of("step", "salvage")));
        String salvage = EventDescriptions.detail("AGENT_STEP_STARTED", Map.of(
                "step", "salvage", "repairs", 6, "argsLength", 20408,
                "provider", "88api", "model", "deepseek-v4.1-flash"));
        assertTrue(salvage.contains("已修复定界符后采用"));
        assertTrue(salvage.contains("修复 6 处"));
        assertTrue(salvage.contains("88api/deepseek-v4.1-flash"));

        String retry = EventDescriptions.detail("AGENT_STEP_STARTED", Map.of(
                "step", "retry", "retry", 1, "maxRetries", 2, "reason", "结果 JSON 不完整，要求重新完整提交"));
        assertTrue(retry.startsWith("结果 JSON 不完整，要求重新完整提交（第 1/2 次）"));
    }

    @Test
    void resultReadyDoesNotExposePayload() {
        assertEquals("分析结果已生成", EventDescriptions.detail("RESULT_READY",
                Map.of("risks", "会很大")));
    }

    @Test
    void truncatesLongErrorMessages() {
        String detail = EventDescriptions.detail("ERROR_RAISED",
                Map.of("code", "GW_TASK_TIMEOUT", "message", "x".repeat(300)));
        assertTrue(detail.startsWith("GW_TASK_TIMEOUT："));
        assertEquals(241, detail.length());
    }

    @Test
    void translatesThinkingEventsWithoutFullText() {
        assertEquals("思考过程", EventDescriptions.label("AGENT_THINKING"));
        assertEquals("第 2 步思考 · 2.6 万字 · 用时 96.5s · 未完成的尝试",
                EventDescriptions.detail("AGENT_THINKING", Map.of(
                        "turn", 1, "step", 2, "chars", 26493, "durationMs", 96500, "source", "attempt")));
        assertEquals("已思考 45.0s · 88api/deepseek-v4-flash",
                EventDescriptions.detail("AGENT_STEP_STARTED", Map.of(
                        "step", "thinking", "elapsedMs", 45000,
                        "provider", "88api", "model", "deepseek-v4-flash")));
        assertEquals("思考中", EventDescriptions.label("AGENT_STEP_STARTED", Map.of("step", "thinking")));
        Map<String, Object> view = EventDescriptions.view(Map.of(
                "seq", 9,
                "type", "AGENT_THINKING",
                "payload", Map.of("turn", 1, "step", 2, "chars", 26493),
                "at", "2026-12-06T04:08:04Z"));
        assertEquals(1, view.get("turn"));
        assertEquals(2, view.get("step"));
    }

    @Test
    void translatesModelFallbackAndUpstreamRetry() {
        assertEquals("上游重试",
                EventDescriptions.label("AGENT_STEP_STARTED", Map.of("step", "upstream-retry")));
        String upstream = EventDescriptions.detail("AGENT_STEP_STARTED", Map.of(
                "step", "upstream-retry", "retry", 1, "maxRetries", 1, "delayMs", 500,
                "provider", "baidu", "model", "qwen38-27b",
                "reason", "模型服务上游流式异常，DSH 自动重试",
                "error", "terminated: other side closed (UND_ERR_SOCKET)"));
        assertTrue(upstream.contains("模型服务上游流式异常，DSH 自动重试"));
        assertTrue(upstream.contains("第 1/1 次"));
        assertTrue(upstream.contains("500ms 后续跑"));
        assertTrue(upstream.contains("baidu/qwen38-27b"));
        assertTrue(upstream.contains("UND_ERR_SOCKET"));

        assertEquals("切换备用模型",
                EventDescriptions.label("AGENT_STEP_STARTED", Map.of("step", "fallback")));
        String fallback = EventDescriptions.detail("AGENT_STEP_STARTED", Map.of(
                "step", "fallback",
                "from", Map.of("provider", "baidu", "model", "qwen38-27b"),
                "to", Map.of("provider", "backup-route", "model", "backup-model"),
                "error", "terminated: other side closed (UND_ERR_SOCKET)"));
        assertTrue(fallback.contains("baidu/qwen38-27b → backup-route/backup-model"));
        assertTrue(fallback.contains("UND_ERR_SOCKET"));
    }

    @Test
    void buildsViewFromRecord() {
        TaskEventRecord record = new TaskEventRecord("evt_1", 3, "TOOL_CALL_STARTED",
                Map.of("toolName", "inloe_project_query", "toolLevel", "T1"),
                Instant.parse("2026-12-06T04:08:04Z"));
        Map<String, Object> view = EventDescriptions.view(record);
        assertEquals(3, view.get("seq"));
        assertEquals("调用工具", view.get("label"));
        assertEquals("查询项目信息（T1）", view.get("detail"));
        assertEquals("2026-12-06T04:08:04Z", view.get("at"));
    }
}
