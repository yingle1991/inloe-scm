package com.inloe.poc.bid.parse;

import java.util.List;

/** 解析出的原文块：seq 为文档流序号，locator 为可读定位，sourceHash 为指纹。 */
public record BidParsedBlock(
        int seq,
        String kind,
        String style,
        Integer level,
        String chapter,
        String section,
        Integer page,
        Integer tableIndex,
        Integer rowIndex,
        String text,
        int charCount,
        List<String> cells,
        String sourceHash,
        String locator) {
}
