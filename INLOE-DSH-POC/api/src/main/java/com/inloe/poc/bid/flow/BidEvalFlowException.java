package com.inloe.poc.bid.flow;

/** 评标流程编排异常：带机器可读错误码与建议 HTTP 状态码，控制器统一映射。 */
public class BidEvalFlowException extends RuntimeException {

    private final String code;
    private final int status;

    public BidEvalFlowException(String code, int status, String message) {
        super(message);
        this.code = code;
        this.status = status;
    }

    public String code() {
        return code;
    }

    public int status() {
        return status;
    }

    public static BidEvalFlowException badRequest(String code, String message) {
        return new BidEvalFlowException(code, 400, message);
    }

    public static BidEvalFlowException notFound(String message) {
        return new BidEvalFlowException("FLOW_NOT_FOUND", 404, message);
    }

    public static BidEvalFlowException templateNotFound(String message) {
        return new BidEvalFlowException("FLOW_TEMPLATE_NOT_FOUND", 404, message);
    }

    public static BidEvalFlowException conflict(String code, String message) {
        return new BidEvalFlowException(code, 409, message);
    }

    public static BidEvalFlowException cancelled(String message) {
        return new BidEvalFlowException("FLOW_CANCELLED", 409, message);
    }

    public static BidEvalFlowException stepFailed(String code, String message) {
        return new BidEvalFlowException(code, 502, message);
    }
}
