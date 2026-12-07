package com.inloe.poc.data;

import com.inloe.poc.bid.tools.BidToolParam;
import java.util.List;
import org.springframework.stereotype.Component;

/** 集团招采看板汇总：总量、金额、榜单、品类/月度/城市/类型分布。 */
@Component
public class DataProcurementSummaryTool extends DataReadTool {

    public DataProcurementSummaryTool(DataMcpClient client) {
        super(client, "procurement_summary", "inloe_data_procurement_summary", "招采看板汇总",
                "集团招采汇总：供应商总数、成交方案数与去重金额、参与报价数，以及采购方式/采购单位/中标金额与"
                        + "活跃度 TOP、品类、月度趋势、城市、类型分布。",
                List.of(
                        BidToolParam.integer("months", false, "统计近 N 月，默认 12"),
                        BidToolParam.integer("top_n", false, "榜单条数 3..20，默认 10")));
    }
}
