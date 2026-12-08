package com.inloe.poc.bid.tools;

import com.inloe.poc.bid.BidConstants;
import com.inloe.poc.bid.BidProject;
import com.inloe.poc.bid.BidProjectRepository;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 创建项目（T2）：一个招标/投标任务的业务容器，后续文档、条款、结论都挂在项目下。 */
@Component
public class BidProjectCreateTool implements BidTool {

    private final BidProjectRepository projects;
    private final BidToolSpec spec;

    public BidProjectCreateTool(BidProjectRepository projects) {
        this.projects = projects;
        this.spec = new BidToolSpec("inloe_bid_project_create", "创建项目", BidToolLevel.T2,
                "创建招投标项目。同名项目不去重，返回 projectId 供后续工具使用。",
                List.of(
                        BidToolParam.string("name", true, "项目名称，上限 255 字"),
                        BidToolParam.string("code", false, "招标编号，上限 64 字"),
                        BidToolParam.string("buyer", false, "招标人/采购单位，上限 255 字"),
                        BidToolParam.enumOf("stage", false, "项目阶段，默认 tender", BidConstants.PROJECT_STAGES),
                        BidToolParam.string("note", false, "备注，上限 1000 字")));
    }

    @Override
    public BidToolSpec spec() {
        return spec;
    }

    @Override
    public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
        String name = bounded(params.get("name"), 255, "name");
        String code = bounded(params.get("code"), 64, "code");
        String buyer = bounded(params.get("buyer"), 255, "buyer");
        String note = bounded(params.get("note"), 1000, "note");
        String stage = BidDocumentListTool.str(params.get("stage"));
        if (stage == null) {
            stage = BidConstants.PROJECT_STAGES.get(0);
        }
        BidProject created = projects.create(context.tenantId(), context.orgId(), name, code, buyer, stage, note);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schemaVersion", BidConstants.SCHEMA_VERSION);
        result.put("tenantId", context.tenantId());
        result.put("projectId", created.projectId());
        result.put("project", created.toMap());
        return result;
    }

    private static String bounded(Object value, int max, String field) {
        String text = BidDocumentListTool.str(value);
        if (text != null && text.length() > max) {
            throw BidToolException.badParam(field + " 超长（上限 " + max + " 字符）");
        }
        return text;
    }
}
