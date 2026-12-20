package com.inloe.poc.datahub;

import com.inloe.poc.bid.tools.BidToolException;

/** 轻量只读数据中台的契约错误码。 */
public final class DatahubErrors {

    public static final String INVALID = "DATAHUB_INVALID";
    public static final String FORBIDDEN = "DATAHUB_FORBIDDEN";
    public static final String UNAVAILABLE = "DATAHUB_UNAVAILABLE";
    public static final String TIMEOUT = "DATAHUB_TIMEOUT";

    private DatahubErrors() {
    }

    public static BidToolException invalid(String message) {
        return new BidToolException(400, INVALID, message);
    }

    public static BidToolException forbidden(String message) {
        return new BidToolException(403, FORBIDDEN, message);
    }

    public static BidToolException unavailable(String message) {
        return new BidToolException(503, UNAVAILABLE, message);
    }

    public static BidToolException timeout(String message) {
        return new BidToolException(504, TIMEOUT, message);
    }
}
