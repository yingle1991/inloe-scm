package com.inloe.poc.data;

import com.inloe.poc.bid.tools.BidToolParam;
import java.util.List;
import org.springframework.stereotype.Component;

/** 报价/报名记录：参与了哪些项目、报价多少。 */
@Component
public class DataQuoteQueryTool extends DataReadTool {

    public DataQuoteQueryTool(DataMcpClient client) {
        super(client, "quote_query", "inloe_data_quote_query", "报价参与查询",
                "查询报价/报名记录：按供应商、项目、采购单位、品类与日期范围筛选；默认仅实际报价（is_quote=true）。"
                        + "日期格式 YYYY-MM-DD，limit 1..200。",
                List.of(
                        BidToolParam.string("supplier_name", false, "供应商全称（精确）"),
                        BidToolParam.string("project_name", false, "项目名称（模糊）"),
                        BidToolParam.string("company_name", false, "采购单位（模糊）"),
                        BidToolParam.string("purchase_method_desc", false, "采购方式"),
                        BidToolParam.string("date_from", false, "起始日期 YYYY-MM-DD"),
                        BidToolParam.string("date_to", false, "结束日期 YYYY-MM-DD"),
                        BidToolParam.string("big_class_name", false, "大类"),
                        BidToolParam.string("mid_class_name", false, "中类"),
                        BidToolParam.string("small_class_name", false, "小类"),
                        BidToolParam.bool("is_quote", false, "是否仅实际报价，默认 true"),
                        BidToolParam.integer("limit", false, "返回条数，1..200")));
    }
}
