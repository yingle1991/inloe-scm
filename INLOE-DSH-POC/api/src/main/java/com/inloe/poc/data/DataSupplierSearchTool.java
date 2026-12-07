package com.inloe.poc.data;

import com.inloe.poc.bid.tools.BidToolParam;
import java.util.List;
import org.springframework.stereotype.Component;

/** 供应商模糊搜索：名称/编码/城市，回答前先用它确认供应商全称。 */
@Component
public class DataSupplierSearchTool extends DataReadTool {

    public DataSupplierSearchTool(DataMcpClient client) {
        super(client, "supplier_search", "inloe_data_supplier_search", "供应商搜索",
                "按名称模糊、编码精确或城市检索供应商，用于确认供应商全称后再查画像/中标/报价。",
                List.of(
                        BidToolParam.string("keyword", false, "供应商名称模糊关键词"),
                        BidToolParam.string("company_code", false, "供应商编码（精确）"),
                        BidToolParam.string("city", false, "城市"),
                        BidToolParam.integer("limit", false, "返回条数，1..200")));
    }
}
