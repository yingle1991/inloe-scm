package com.inloe.poc.data;

import com.inloe.poc.bid.tools.BidToolParam;
import java.util.List;
import org.springframework.stereotype.Component;

/** 中标/定标记录：某公司中标了什么、某项目谁中标。 */
@Component
public class DataDealQueryTool extends DataReadTool {

    public DataDealQueryTool(DataMcpClient client) {
        super(client, "deal_query", "inloe_data_deal_query", "中标成交查询",
                "查询中标/定标记录：按供应商、项目名称、采购单位、采购方式与日期范围筛选。"
                        + "日期格式 YYYY-MM-DD，limit 1..200。",
                List.of(
                        BidToolParam.string("supplier_name", false, "供应商全称（精确）"),
                        BidToolParam.string("project_name", false, "项目名称（模糊）"),
                        BidToolParam.string("company_name", false, "采购单位（模糊）"),
                        BidToolParam.string("purchase_method_desc", false, "采购方式"),
                        BidToolParam.string("date_from", false, "起始日期 YYYY-MM-DD"),
                        BidToolParam.string("date_to", false, "结束日期 YYYY-MM-DD"),
                        BidToolParam.integer("limit", false, "返回条数，1..200")));
    }
}
