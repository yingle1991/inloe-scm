package com.inloe.poc.bid.tools;

/** 工具调用异常：携带契约错误码与 HTTP 状态，由控制器统一转成 {error:{code,message}}。 */
public class BidToolException extends RuntimeException {

    public static final String TOOL_NOT_FOUND = "BID_TOOL_NOT_FOUND";
    public static final String PARAM_INVALID = "BID_TOOL_PARAM_INVALID";
    public static final String PARAM_UNKNOWN = "BID_TOOL_PARAM_UNKNOWN";
    public static final String FORBIDDEN = "BID_TOOL_FORBIDDEN";
    public static final String EXEC_FAILED = "BID_TOOL_EXEC_FAILED";
    public static final String TOKEN_MISSING = "INTERNAL_TOKEN_MISSING";
    public static final String TOKEN_INVALID = "INTERNAL_TOKEN_INVALID";
    public static final String TOKEN_EXPIRED = "INTERNAL_TOKEN_EXPIRED";
    public static final String DOCUMENT_NOT_FOUND = "BID_DOCUMENT_NOT_FOUND";
    public static final String DOCUMENT_NOT_READY = "BID_DOCUMENT_NOT_READY";
    public static final String PARSE_UNSUPPORTED = "BID_PARSE_UNSUPPORTED";
    public static final String PARSE_EMPTY = "BID_PARSE_EMPTY";
    public static final String PARSE_FAILED = "BID_PARSE_FAILED";
    public static final String STORAGE_UNAVAILABLE = "BID_STORAGE_UNAVAILABLE";
    public static final String CLAUSE_NOT_FOUND = "BID_CLAUSE_NOT_FOUND";
    public static final String FINDING_NOT_FOUND = "BID_FINDING_NOT_FOUND";
    public static final String ARTIFACT_NOT_FOUND = "BID_ARTIFACT_NOT_FOUND";
    public static final String PROJECT_NOT_FOUND = "BID_PROJECT_NOT_FOUND";

    private final String code;
    private final int status;

    public BidToolException(int status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public static BidToolException notFound(String toolName) {
        return new BidToolException(404, TOOL_NOT_FOUND, "未注册的工具：" + toolName);
    }

    public static BidToolException badParam(String message) {
        return new BidToolException(400, PARAM_INVALID, message);
    }

    public static BidToolException unknownParam(String message) {
        return new BidToolException(400, PARAM_UNKNOWN, message);
    }

    public static BidToolException forbidden(String message) {
        return new BidToolException(403, FORBIDDEN, message);
    }

    public static BidToolException failed(String message) {
        return new BidToolException(500, EXEC_FAILED, message);
    }

    public static BidToolException unauthorized(String code, String message) {
        return new BidToolException(401, code, message);
    }

    public static BidToolException clauseNotFound(String clauseId) {
        return new BidToolException(404, CLAUSE_NOT_FOUND, "条款不存在：" + clauseId);
    }

    public static BidToolException findingNotFound(String findingId) {
        return new BidToolException(404, FINDING_NOT_FOUND, "结论不存在：" + findingId);
    }

    public static BidToolException projectNotFound(String projectId) {
        return new BidToolException(404, PROJECT_NOT_FOUND, "项目不存在：" + projectId);
    }

    public static BidToolException artifactNotFound(String artifactId) {
        return new BidToolException(404, ARTIFACT_NOT_FOUND, "产物不存在：" + artifactId);
    }

    public static BidToolException documentNotFound(String documentId) {
        return new BidToolException(404, DOCUMENT_NOT_FOUND, "文档不存在或不属于当前项目：" + documentId);
    }

    public static BidToolException documentNotReady(String documentId) {
        return new BidToolException(409, DOCUMENT_NOT_READY, "文档尚未完成上传校验，无法解析：" + documentId);
    }

    public static BidToolException unsupported(String message) {
        return new BidToolException(400, PARSE_UNSUPPORTED, message);
    }

    public static BidToolException parseEmpty(String message) {
        return new BidToolException(422, PARSE_EMPTY, message);
    }

    public static BidToolException parseFailed(String message) {
        return new BidToolException(500, PARSE_FAILED, message);
    }

    public static BidToolException storageUnavailable(String message) {
        return new BidToolException(503, STORAGE_UNAVAILABLE, message);
    }

    public String code() {
        return code;
    }

    public int status() {
        return status;
    }
}
