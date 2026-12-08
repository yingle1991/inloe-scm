package com.inloe.poc.bid.tools;

import com.inloe.poc.bid.BidConstants;
import com.inloe.poc.bid.BidProjectRepository;
import com.inloe.poc.bid.BidProjectSummary;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 项目列表（T1）：按创建时间倒序，附文档/条款/结论计数。 */
@Component
public class BidProjectListTool implements BidTool {

    private final BidProjectRepository projects;
    private final BidToolSpec spec;

    public BidProjectListTool(BidProjectRepository projects) {
        this.projects = projects;
        this.spec = new BidToolSpec("inloe_bid_project_list", "项目列表", BidToolLevel.T1,
                "列出当前租户的招投标项目（按创建时间倒序），含每个项目的文档数、条款数与结论数。",
                List.of(BidToolParam.integer("limit", false, "返回条数，默认 30，上限 200")));
    }

    @Override
    public BidToolSpec spec() {
        return spec;
    }

    @Override
    public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
        int limit = BidDocumentListTool.clamp(params.get("limit"), 30, 1, 200);
        List<BidProjectSummary> rows = context.orgId() == null || context.orgId().isBlank()
                ? projects.listSummaries(context.tenantId(), limit)
                : projects.listSummaries(context.tenantId(), java.util.Set.of(context.orgId()), limit);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schemaVersion", BidConstants.SCHEMA_VERSION);
        result.put("tenantId", context.tenantId());
        result.put("count", rows.size());
        result.put("projects", rows.stream().map(BidProjectSummary::toMap).toList());
        return result;
    }
}
