package com.inloe.poc.bid.parse;

import com.inloe.poc.bid.BidDocumentView;

/** 解析原件读取入口：仅依赖对象存储已启用的部署形态。 */
public interface BidDocumentSource {

    byte[] read(BidDocumentView document);
}
