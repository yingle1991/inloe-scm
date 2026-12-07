package com.inloe.poc.bid.parse;

import java.util.List;
import java.util.Map;

/** 解析结果：块序列 + 统计口径 + 标题树/目录（供登记与导出复用）。 */
public record BidParseResult(
        String docType,
        List<BidParsedBlock> blocks,
        Map<String, Object> stats,
        List<Map<String, Object>> headings,
        List<Map<String, Object>> toc) {
}
