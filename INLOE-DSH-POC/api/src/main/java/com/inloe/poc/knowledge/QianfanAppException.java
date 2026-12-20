package com.inloe.poc.knowledge;

import org.springframework.http.HttpStatus;

/** 千帆数据库问答应用调用异常：携带对外错误码与 HTTP 状态。 */
public class QianfanAppException extends RuntimeException {

    public static final String INVALID = "QIANFAN_DB_INVALID";
    public static final String UNAVAILABLE = "QIANFAN_DB_UNAVAILABLE";
    public static final String AUTH_FAILED = "QIANFAN_DB_AUTH_FAILED";
    public static final String TIMEOUT = "QIANFAN_DB_TIMEOUT";
    public static final String REJECTED = "QIANFAN_DB_REJECTED";
    public static final String ERROR = "QIANFAN_DB_ERROR";

    private final String code;
    private final HttpStatus status;

    public QianfanAppException(String code, HttpStatus status, String message) {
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

    static QianfanAppException invalid(String message) {
        return new QianfanAppException(INVALID, HttpStatus.BAD_REQUEST, message);
    }

    static QianfanAppException unavailable(String message) {
        return new QianfanAppException(UNAVAILABLE, HttpStatus.SERVICE_UNAVAILABLE, message);
    }

    static QianfanAppException authFailed(String message) {
        return new QianfanAppException(AUTH_FAILED, HttpStatus.BAD_GATEWAY, message);
    }

    static QianfanAppException timeout(String message) {
        return new QianfanAppException(TIMEOUT, HttpStatus.GATEWAY_TIMEOUT, message);
    }

    static QianfanAppException rejected(String message) {
        return new QianfanAppException(REJECTED, HttpStatus.BAD_REQUEST, message);
    }

    static QianfanAppException error(String message) {
        return new QianfanAppException(ERROR, HttpStatus.BAD_GATEWAY, message);
    }
}
