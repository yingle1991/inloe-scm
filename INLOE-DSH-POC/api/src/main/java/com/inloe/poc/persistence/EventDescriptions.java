package com.inloe.poc.persistence;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 把网关事件翻译成前台可读文案。
 * 只提取 type 与少量 payload 字段，RESULT_READY 等大 payload 不展开。
 */
public final class EventDescriptions {

    private static final int MAX_DETAIL = 240;

    private EventDescriptions() {
    }

    public static String label(String type) {
        String value = type == null ? "" : type;
        return switch (value) {
            case "TASK_STATE_CHANGED" -> "状态变更";
            case "AGENT_STEP_STARTED" -> "开始执行";
            case "AGENT_STEP_ENDED" -> "结束执行";
            case "TOOL_CALL_STARTED" -> "调用工具";
            case "TOOL_CALL_ENDED" -> "工具返回";
            case "AGENT_THINKING" -> "思考过程";
            case "APPROVAL_REQUIRED" -> "等待审批";
            case "APPROVAL_RESOLVED" -> "审批完成";
            case "RESULT_READY" -> "结果就绪";
            case "ERROR_RAISED" -> "发生错误";
            default -> value;
        };
    }

    /** 按事件载荷细化标签：把“开始/结束执行”落到具体环节（推理轮次、会话、审批、重试）。 */
    public static String label(String type, Map<String, Object> payload) {
        Map<String, Object> p = payload == null ? Map.of() : payload;
        String value = type == null ? "" : type;
        if ("AGENT_STEP_STARTED".equals(value)) {
            String step = str(p.get("step"));
            if ("thinking".equals(step)) {
                return "思考中";
            }
            if ("retry".equals(step)) {
                return "自动重试";
            }
            if ("upstream-retry".equals(step)) {
                return "上游重试";
            }
            if ("salvage".equals(step)) {
                return "结果修复";
            }
            if ("fallback".equals(step)) {
                return "切换备用模型";
            }
            if ("session.status".equals(step)) {
                return "会话状态";
            }
            if ("runtime-attached".equals(step)) {
                return "运行时挂载";
            }
            if (step.startsWith("subagent.")) {
                return "子代理启动";
            }
            if (p.get("data") instanceof Map<?, ?> data && data.get("turn") != null) {
                return "推理开始";
            }
        }
        if ("AGENT_STEP_ENDED".equals(value)) {
            if ("turn/end".equals(str(p.get("dshType")))) {
                return "推理结束";
            }
            if ("approval".equals(str(p.get("step")))) {
                return "审批环节";
            }
            if (str(p.get("step")).startsWith("subagent.")) {
                return "子代理结束";
            }
        }
        return label(value);
    }

    public static Map<String, Object> view(TaskEventRecord event) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("seq", event.seq());
        view.put("type", event.type());
        view.put("label", label(event.type(), event.payload()));
        view.put("detail", detail(event.type(), event.payload()));
        view.put("at", event.at() == null ? null : event.at().toString());
        addThinkingRef(view, event.type(), event.payload());
        return view;
    }

    public static Map<String, Object> view(Map<?, ?> raw) {
        String type = raw.get("type") == null ? "" : String.valueOf(raw.get("type"));
        @SuppressWarnings("unchecked")
        Map<String, Object> payload = raw.get("payload") instanceof Map<?, ?> map
                ? (Map<String, Object>) map
                : Map.of();
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("seq", raw.get("seq"));
        view.put("type", type);
        view.put("label", label(type, payload));
        view.put("detail", detail(type, payload));
        view.put("at", raw.get("at"));
        addThinkingRef(view, type, payload);
        return view;
    }

    /** 前端按 turn/step 拉取对应思考原文，事件体本身不带全文。 */
    private static void addThinkingRef(Map<String, Object> view, String type, Map<String, Object> payload) {
        if (!"AGENT_THINKING".equals(type) || payload == null) {
            return;
        }
        view.put("turn", payload.get("turn"));
        view.put("step", payload.get("step"));
    }

    public static String detail(String type, Map<String, Object> payload) {
        Map<String, Object> p = payload == null ? Map.of() : payload;
        String value = switch (type == null ? "" : type) {
            case "TASK_STATE_CHANGED" -> stateDetail(p.get("from"), p.get("to"));
            case "AGENT_STEP_STARTED" -> stepStarted(p);
            case "AGENT_STEP_ENDED" -> stepEnded(p);
            case "TOOL_CALL_STARTED" -> toolStarted(p);
            case "TOOL_CALL_ENDED" -> toolEnded(p);
            case "AGENT_THINKING" -> thinkingDetail(p);
            case "APPROVAL_REQUIRED" -> approvalRequired(p);
            case "APPROVAL_RESOLVED" -> approvalResolved(p);
            case "RESULT_READY" -> "分析结果已生成";
            case "ERROR_RAISED" -> errorDetail(p);
            default -> "";
        };
        return truncate(value);
    }

    public static String stateLabel(String state) {
        if (state == null || state.isEmpty()) {
            return "";
        }
        return switch (state) {
            case "CREATED" -> "已创建";
            case "AUTHORIZED" -> "已授权";
            case "QUEUED" -> "排队中";
            case "RUNNING" -> "执行中";
            case "WAITING_APPROVAL" -> "待审批";
            case "COMPLETED" -> "已完成";
            case "FAILED" -> "失败";
            case "CANCELLED" -> "已取消";
            case "TIMEOUT" -> "超时";
            default -> state;
        };
    }

    private static String stateDetail(Object from, Object to) {
        String target = stateLabel(str(to));
        if (from == null || str(from).isEmpty()) {
            return "任务创建：" + target;
        }
        return stateLabel(str(from)) + " → " + target;
    }

    private static String stepStarted(Map<String, Object> p) {
        String step = str(p.get("step"));
        String name = str(p.get("name"));
        if ("thinking".equals(step)) {
            String elapsed = duration(str(p.get("elapsedMs")));
            String model = modelLabel(p);
            return "已思考 " + (elapsed.isEmpty() ? "…" : elapsed)
                    + (model.isEmpty() ? "" : " · " + model);
        }
        if ("session.status".equals(step)) {
            String head = "idle".equals(str(p.get("status"))) ? "会话空闲待命" : "会话已启动";
            String model = modelLabel(p);
            String pid = str(p.get("pid"));
            return head
                    + (model.isEmpty() ? "" : " · " + model)
                    + (pid.isEmpty() ? "" : " · PID " + pid);
        }
        if ("runtime-attached".equals(step)) {
            String model = modelLabel(p);
            return "运行时已挂载" + (model.isEmpty() ? "" : " · " + model);
        }
        if ("retry".equals(step)) {
            return retryDetail(p);
        }
        if ("upstream-retry".equals(step)) {
            return retryDetail(p);
        }
        if ("salvage".equals(step)) {
            return salvageDetail(p);
        }
        if ("fallback".equals(step)) {
            return fallbackDetail(p);
        }
        if (p.get("data") instanceof Map<?, ?> data && data.get("turn") != null) {
            String turn = "第 " + str(data.get("turn")) + " 轮推理开始";
            if ("auto-retry".equals(str(p.get("note")))) {
                turn += "（自动重试续跑）";
            }
            String model = modelLabel(p);
            return turn + (model.isEmpty() ? "" : " · " + model);
        }
        if (step.isEmpty()) {
            return "";
        }
        return (isAllDigits(step) ? "步骤 " + step + " 开始" : "开始：" + step)
                + (name.isEmpty() ? "" : "（" + name + "）");
    }

    private static String retryDetail(Map<String, Object> p) {
        String attempt = str(p.get("retry"));
        String max = str(p.get("maxRetries"));
        String counter = attempt.isEmpty()
                ? ""
                : "（第 " + attempt + (max.isEmpty() ? "" : "/" + max) + " 次）";
        String reason = str(p.get("reason"));
        StringBuilder sb = new StringBuilder(reason.isEmpty() ? "模型服务临时不可用，自动重试" : reason).append(counter);
        String delay = str(p.get("delayMs"));
        if (!delay.isEmpty() && isAllDigits(delay)) {
            long ms = Long.parseLong(delay);
            sb.append(" · ").append(ms >= 1000 ? (ms / 1000) + "s" : ms + "ms").append(" 后续跑");
        }
        String model = modelLabel(p);
        if (!model.isEmpty()) {
            sb.append(" · ").append(model);
        }
        String error = shortText(str(p.get("error")), 120);
        if (!error.isEmpty()) {
            sb.append(" · 上游：").append(error);
        }
        return sb.toString();
    }

    private static String salvageDetail(Map<String, Object> p) {
        String repairs = str(p.get("repairs"));
        StringBuilder sb = new StringBuilder("结果 JSON 不完整，已修复定界符后采用");
        if (!repairs.isEmpty() && isAllDigits(repairs)) {
            sb.append(" · 修复 ").append(repairs).append(" 处");
        }
        String model = modelLabel(p);
        if (!model.isEmpty()) {
            sb.append(" · ").append(model);
        }
        return sb.toString();
    }

    private static String fallbackDetail(Map<String, Object> p) {
        String from = pairLabel(p.get("from"));
        String to = pairLabel(p.get("to"));
        StringBuilder sb = new StringBuilder("主模型上游异常，切换备用模型续跑");
        if (!from.isEmpty() || !to.isEmpty()) {
            sb.append(" · ").append(from.isEmpty() ? "主模型" : from)
                    .append(" → ").append(to.isEmpty() ? "备用模型" : to);
        }
        String error = shortText(str(p.get("error")), 120);
        if (!error.isEmpty()) {
            sb.append(" · 原因：").append(error);
        }
        return sb.toString();
    }

    private static String pairLabel(Object value) {
        if (!(value instanceof Map<?, ?> map)) {
            return "";
        }
        String provider = str(map.get("provider"));
        String model = str(map.get("model"));
        if (provider.isEmpty()) {
            return model;
        }
        return model.isEmpty() ? provider : provider + "/" + model;
    }

    private static String stepEnded(Map<String, Object> p) {
        String step = str(p.get("step"));
        if ("turn/end".equals(str(p.get("dshType")))) {
            Object turn = p.get("data") instanceof Map<?, ?> data ? data.get("turn") : p.get("turn");
            StringBuilder sb = new StringBuilder(turn == null ? "推理结束" : "第 " + str(turn) + " 轮推理结束");
            String duration = duration(str(p.get("durationMs")));
            if (!duration.isEmpty()) {
                sb.append(" · 用时 ").append(duration);
            }
            String tools = str(p.get("toolCalls"));
            if (!tools.isEmpty() && isAllDigits(tools)) {
                sb.append(" · 工具 ").append(tools).append(" 次");
            }
            String reason = turnErrorReason(p.get("data"));
            if (!reason.isEmpty()) {
                sb.append(" · 上游错误：").append(shortText(reason, 100));
            }
            return sb.toString();
        }
        if ("approval".equals(step)) {
            return "审批环节结束";
        }
        if (step.isEmpty()) {
            return Boolean.FALSE.equals(p.get("ok")) ? "执行失败" : "执行结束";
        }
        return (isAllDigits(step) ? "步骤 " + step + " 结束" : step + " 结束")
                + (Boolean.FALSE.equals(p.get("ok")) ? "（失败）" : "");
    }

    private static String turnErrorReason(Object data) {
        if (!(data instanceof Map<?, ?> map)) {
            return "";
        }
        if (!(map.get("reason") instanceof Map<?, ?> reason) || !"error".equals(str(reason.get("kind")))) {
            return "";
        }
        return reason.get("error") instanceof Map<?, ?> error ? str(error.get("message")) : "";
    }

    private static String modelLabel(Map<String, Object> p) {
        String provider = str(p.get("provider"));
        String model = str(p.get("model"));
        if (provider.isEmpty()) {
            return model;
        }
        return model.isEmpty() ? provider : provider + "/" + model;
    }

    private static String duration(String ms) {
        if (ms.isEmpty() || !isAllDigits(ms)) {
            return "";
        }
        long value = Long.parseLong(ms);
        if (value < 1000) {
            return value + "ms";
        }
        return String.format(java.util.Locale.ROOT, "%.1fs", value / 1000.0);
    }

    private static String shortText(String value, int max) {
        if (value.length() <= max) {
            return value;
        }
        return value.substring(0, max - 1) + "…";
    }

    private static boolean isAllDigits(String value) {
        if (value.isEmpty()) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            if (!Character.isDigit(value.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static String thinkingDetail(Map<String, Object> p) {
        StringBuilder sb = new StringBuilder();
        String step = str(p.get("step"));
        String turn = str(p.get("turn"));
        if (!step.isEmpty()) {
            sb.append("第 ").append(step).append(" 步思考");
        } else if (!turn.isEmpty()) {
            sb.append("第 ").append(turn).append(" 轮思考");
        } else {
            sb.append("模型思考");
        }
        String chars = humanChars(p.get("chars"));
        if (!chars.isEmpty()) {
            sb.append(" · ").append(chars);
        }
        String elapsed = duration(str(p.get("durationMs")));
        if (!elapsed.isEmpty()) {
            sb.append(" · 用时 ").append(elapsed);
        }
        if ("attempt".equals(str(p.get("source")))) {
            sb.append(" · 未完成的尝试");
        }
        return sb.toString();
    }

    private static String humanChars(Object value) {
        String raw = str(value);
        if (raw.isEmpty() || !isAllDigits(raw)) {
            return "";
        }
        long chars = Long.parseLong(raw);
        if (chars >= 10000) {
            return String.format(java.util.Locale.ROOT, "%.1f 万字", chars / 10000.0);
        }
        return chars + " 字";
    }

    private static String toolStarted(Map<String, Object> p) {
        String tool = toolName(str(p.get("toolName")));
        String level = str(p.get("toolLevel"));
        return level.isEmpty() ? tool : tool + "（" + level + "）";
    }

    private static String toolEnded(Map<String, Object> p) {
        String tool = toolName(str(p.get("toolName")));
        String result = Boolean.FALSE.equals(p.get("ok")) ? "失败" : "成功";
        Object duration = p.get("durationMs");
        return tool + " · " + result + (duration == null ? "" : " · " + str(duration) + "ms");
    }

    private static String approvalRequired(Map<String, Object> p) {
        String tool = toolName(str(p.get("tool")));
        String level = str(p.get("level"));
        return tool + (level.isEmpty() ? "" : "（" + level + "）") + " 需人工审批";
    }

    private static String approvalResolved(Map<String, Object> p) {
        String decision = "reject".equals(str(p.get("decision"))) ? "审批驳回" : "审批通过";
        String reason = str(p.get("reason"));
        return reason.isEmpty() ? decision : decision + "：" + reason;
    }

    private static String errorDetail(Map<String, Object> p) {
        String code = str(p.get("code"));
        String message = str(p.get("message"));
        if (code.isEmpty()) {
            return message;
        }
        return message.isEmpty() ? code : code + "：" + message;
    }

    private static String toolName(String name) {
        return switch (name) {
            case "inloe_project_query" -> "查询项目信息";
            case "inloe_result_submit" -> "提交分析结果";
            case "inloe_document_extract" -> "读取招标文件";
            default -> name;
        };
    }

    private static String truncate(String value) {
        if (value == null) {
            return "";
        }
        return value.length() <= MAX_DETAIL ? value : value.substring(0, MAX_DETAIL) + "…";
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
