package com.inloe.poc.knowledge;

import org.springframework.http.HttpStatus;

/** 千帆知识库调用异常：携带对外错误码与 HTTP 状态。 */
public class QianfanKnowledgeException extends RuntimeException {

    public static final String INVALID = "QIANFAN_KB_INVALID";
    public static final String UNAVAILABLE = "QIANFAN_KB_UNAVAILABLE";
    public static final String AUTH_FAILED = "QIANFAN_KB_AUTH_FAILED";
    public static final String TIMEOUT = "QIANFAN_KB_TIMEOUT";
    public static final String REJECTED = "QIANFAN_KB_REJECTED";
    public static final String ERROR = "QIANFAN_KB_ERROR";

    private final String code;
    private final HttpStatus status;

    public QianfanKnowledgeException(String code, HttpStatus status, String message) {
        super(message);
        this.code = code;
        this.status = status;
    }

    public String code() {
        return code;
    }

    public HttpStatus status() {
        return status;
    }

    static QianfanKnowledgeException invalid(String message) {
        return new QianfanKnowledgeException(INVALID, HttpStatus.BAD_REQUEST, message);
    }

    static QianfanKnowledgeException unavailable(String message) {
        return new QianfanKnowledgeException(UNAVAILABLE, HttpStatus.SERVICE_UNAVAILABLE, message);
    }

    static QianfanKnowledgeException authFailed(String message) {
        return new QianfanKnowledgeException(AUTH_FAILED, HttpStatus.BAD_GATEWAY, message);
    }

    static QianfanKnowledgeException timeout(String message) {
        return new QianfanKnowledgeException(TIMEOUT, HttpStatus.GATEWAY_TIMEOUT, message);
    }

    static QianfanKnowledgeException rejected(String message) {
        return new QianfanKnowledgeException(REJECTED, HttpStatus.BAD_REQUEST, message);
    }

    static QianfanKnowledgeException error(String message) {
        return new QianfanKnowledgeException(ERROR, HttpStatus.BAD_GATEWAY, message);
    }
}
