package com.inloe.poc.web;

import com.inloe.poc.auth.AuthRepository;
import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.bid.tools.BidTool;
import com.inloe.poc.bid.tools.BidToolContext;
import com.inloe.poc.bid.tools.BidToolException;
import com.inloe.poc.bid.tools.BidToolLevel;
import com.inloe.poc.bid.tools.BidToolParam;
import com.inloe.poc.bid.tools.BidToolSpec;
import com.inloe.poc.persistence.TaskPage;
import com.inloe.poc.persistence.TaskSummary;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 我的任务列表（T1 只读）：按任务创建人解析登录主体并复用工作台任务组织范围，
 * 供应商不开放；只返回任务元数据，不返回结果正文。
 */
@Component
public class AssistantTaskListTool implements BidTool {

    private static final Set<String> ROLES = Set.of("ADMIN", "ANALYST", "SUBMITTER", "APPROVER");
    private static final List<String> STATES = List.of(
            "CREATED", "AUTHORIZED", "QUEUED", "RUNNING", "WAITING_APPROVAL",
            "COMPLETED", "FAILED", "CANCELLED", "TIMEOUT");

    private final AuthRepository users;
    private final TaskService tasks;
    private final BidToolSpec spec;

    public AssistantTaskListTool(AuthRepository users, TaskService tasks) {
        this.users = users;
        this.tasks = tasks;
        this.spec = new BidToolSpec("inloe_task_list", "我的任务列表", BidToolLevel.T1,
                "按当前账号的组织与角色范围读取可见任务（任务 ID、类型、状态、时间、是否待审批）；"
                        + "只读，不返回结果正文。",
                List.of(
                        BidToolParam.enumOf("state", false, "按任务状态筛选", STATES),
                        BidToolParam.integer("limit", false, "返回条数 1..20，默认 10")));
    }

    @Override
    public BidToolSpec spec() {
        return spec;
    }

    @Override
    public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
        String userId = context.userId();
        if (userId == null || userId.isBlank()) {
            throw BidToolException.forbidden("缺少任务创建人身份，无法读取任务列表");
        }
        PilotUserPrincipal user = users.findById(context.tenantId(), userId)
                .filter(PilotUserPrincipal::isEnabled)
                .orElseThrow(() -> BidToolException.forbidden("任务创建人不存在或已停用"));
        if (!ROLES.contains(user.role())) {
            throw BidToolException.forbidden("当前角色无权读取任务列表");
        }
        int limit = limit(params == null ? null : params.get("limit"));
        List<String> states = List.of();
        if (params != null && params.get("state") != null) {
            String state = String.valueOf(params.get("state")).trim().toUpperCase();
            if (!STATES.contains(state)) {
                throw BidToolException.badParam("state 取值不在枚举内：" + state);
            }
            states = List.of(state);
        }
        TaskPage page = tasks.list(new TaskListRequest(null, states, null, null, null, 1, limit), user);
        List<Map<String, Object>> items = new ArrayList<>();
        for (TaskSummary item : page.items()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("taskId", item.taskId());
            row.put("projectId", item.projectId());
            row.put("taskType", item.taskType());
            row.put("state", item.state());
            row.put("stateChangedAt", item.stateChangedAt());
            row.put("createdAt", item.createdAt());
            row.put("approvalRequired", item.approvalRequired());
            row.put("errorCode", item.errorCode());
            items.add(row);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("tasks", items);
        out.put("total", page.total());
        out.put("page", page.page());
        out.put("size", page.size());
        out.put("hasMore", page.hasMore());
        return out;
    }

    private static int limit(Object raw) {
        if (raw == null) {
            return 10;
        }
        if (!(raw instanceof Integer || raw instanceof Long)) {
            throw BidToolException.badParam("limit 应为整数");
        }
        long value = ((Number) raw).longValue();
        if (value < 1 || value > 20) {
            throw BidToolException.badParam("limit 必须在 1 到 20 之间");
        }
        return (int) value;
    }
}
