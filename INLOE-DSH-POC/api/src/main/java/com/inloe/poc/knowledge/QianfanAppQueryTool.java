package com.inloe.poc.knowledge;

import com.inloe.poc.bid.tools.BidTool;
import com.inloe.poc.bid.tools.BidToolContext;
import com.inloe.poc.bid.tools.BidToolException;
import com.inloe.poc.bid.tools.BidToolLevel;
import com.inloe.poc.bid.tools.BidToolParam;
import com.inloe.poc.bid.tools.BidToolSpec;
import com.inloe.poc.knowledge.QianfanAppDtos.AppRunResponse;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 经营明细数据库问答（T1 只读）：知识库汇总不足时，经千帆数据库问答应用下钻只读履约台账。
 * 仅允许绑定了知识库的行业方案任务调用（任务令牌携带 kbScopeIds）。
 */
@Component
public class QianfanAppQueryTool implements BidTool {

    private final QianfanAppService service;
    private final BidToolSpec spec;

    public QianfanAppQueryTool(QianfanAppService service) {
        this.service = service;
        this.spec = new BidToolSpec("inloe_db_query", "经营明细数据库问答", BidToolLevel.T1,
                "仅当绑定知识库的汇总/口径不足以回答明细问题时调用：经千帆数据库问答应用下钻查询绑定的只读履约台账，"
                        + "返回 answer、events（含查询事件）与 references。只读，仅限绑定知识库的行业方案任务使用。",
                List.of(
                        BidToolParam.string("query", true,
                                "自然语言明细查询问题，写清公司（数科/信息公司）、对象（合同/项目/客户）、"
                                        + "筛选条件（编号/相对方/经办人/状态/日期/金额等）、指标与期间；"
                                        + "最长 2000 字符（自动截断）")));
    }

    @Override
    public BidToolSpec spec() {
        return spec;
    }

    @Override
    public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
        if (context == null || context.kbScopeIds().isEmpty()) {
            throw BidToolException.forbidden("inloe_db_query 仅限绑定知识库的经营分析任务调用");
        }
        String query = params.get("query") instanceof String s ? s : null;
        if (query == null || query.isBlank()) {
            throw BidToolException.badParam("inloe_db_query.query 不能为空");
        }
        try {
            AppRunResponse response = service.queryForTool(context.tenantId(), context.taskId(), query);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("source", "qianfan-database-app");
            result.put("requestId", response.requestId());
            result.put("conversationId", response.conversationId());
            result.put("messageId", response.messageId());
            result.put("answer", response.answer());
            result.put("events", response.events());
            result.put("references", response.references());
            return result;
        } catch (QianfanAppException e) {
            int status = e.status() == null ? 502 : e.status().value();
            throw new BidToolException(status, e.code(), e.getMessage());
        }
    }
}
