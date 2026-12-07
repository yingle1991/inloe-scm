package com.inloe.poc.bid.tools;

import java.util.Map;

/** 招采工具的统一契约：声明 spec，执行时只读上下文与已校验参数。 */
public interface BidTool {

    BidToolSpec spec();

    Map<String, Object> execute(BidToolContext context, Map<String, Object> params);
}
