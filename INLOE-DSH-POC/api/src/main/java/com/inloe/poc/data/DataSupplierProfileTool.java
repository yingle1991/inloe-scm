package com.inloe.poc.data;

import com.inloe.poc.bid.tools.BidToolParam;
import java.util.List;
import org.springframework.stereotype.Component;

/** 单家供应商画像：档案 + 近一年参与/中标方案数 + 中标金额（去重）。 */
@Component
public class DataSupplierProfileTool extends DataReadTool {

    public DataSupplierProfileTool(DataMcpClient client) {
        super(client, "supplier_profile", "inloe_data_supplier_profile", "供应商画像",
                "单家供应商档案与近一年参与、中标方案数及中标金额（已按方案去重）。supplier_name 需精确全称，"
                        + "不确定时先用 inloe_data_supplier_search。",
                List.of(
                        BidToolParam.string("supplier_name", false, "供应商全称（精确）"),
                        BidToolParam.string("company_code", false, "供应商编码（精确）")));
    }
}
