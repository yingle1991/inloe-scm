package com.inloe.poc.bid.clause;

import java.util.List;

/** 归口输入块：解析层原文块的分类视图（含表格单元格，前附表/评分表要靠它拆条款号）。 */
public record BidClauseBlock(
        int seq,
        String kind,
        String text,
        String chapter,
        String section,
        Integer page,
        String locator,
        String sourceHash,
        List<String> cells) {
}
