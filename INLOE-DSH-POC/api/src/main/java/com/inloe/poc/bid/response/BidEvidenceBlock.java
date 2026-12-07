package com.inloe.poc.bid.response;

/** 成套证据块：按投标人聚合多份文件后，块仍需回指到具体文件，人工复核才不用翻目录。 */
public record BidEvidenceBlock(
        int seq,
        String documentId,
        String kind,
        String text,
        String chapter,
        String section,
        Integer page,
        String locator,
        String sourceHash) {
}
