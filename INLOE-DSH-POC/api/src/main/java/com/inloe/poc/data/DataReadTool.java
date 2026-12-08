package com.inloe.poc.data;

import com.inloe.poc.bid.tools.BidTool;
import com.inloe.poc.bid.tools.BidToolContext;
import com.inloe.poc.bid.tools.BidToolLevel;
import com.inloe.poc.bid.tools.BidToolParam;
import com.inloe.poc.bid.tools.BidToolSpec;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 数仓只读查询工具基类：工具名对外带 inloe_data_ 前缀，调用 zc-mcp-gateway 时用原名。
 * 全部 T1，无写操作；meta（data_as_of / mask_level / trace_id）原样透传给上层。
 */
abstract class DataReadTool implements BidTool {

    private final DataMcpClient client;
    private final String mcpName;
    private final BidToolSpec spec;

    protected DataReadTool(DataMcpClient client, String mcpName, String name, String title,
            String description, List<BidToolParam> params) {
        this.client = client;
        this.mcpName = mcpName;
        this.spec = new BidToolSpec(name, title, BidToolLevel.T1, description, params);
    }

    @Override
    public BidToolSpec spec() {
        return spec;
    }

    @Override
    public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
        Map<String, Object> payload = client.callTool(context.tenantId(), context.orgId(), mcpName, params);
        Map<String, Object> result = new LinkedHashMap<>(payload);
        result.put("source", "zc-mcp-gateway");
        return result;
    }
}
