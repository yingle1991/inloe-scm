package com.inloe.poc.issuer;

import org.springframework.http.HttpStatus;

/** 招标侧 API 业务异常：映射契约错误码（docs/issuer-api-contract.md 通用约定）。 */
public class IssuerApiException extends RuntimeException {

    private final HttpStatus status;
    private final String code;

    public IssuerApiException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }

    public static IssuerApiException validation(String message) {
        return new IssuerApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", message);
    }

    public static IssuerApiException reasonRequired(String message) {
        return new IssuerApiException(HttpStatus.BAD_REQUEST, "REASON_REQUIRED", message);
    }

    public static IssuerApiException forbidden(String message) {
        return new IssuerApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", message);
    }

    public static IssuerApiException notFound(String what) {
        return new IssuerApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", what + "不存在或无权访问");
    }

    public static IssuerApiException conflict(String message) {
        return new IssuerApiException(HttpStatus.CONFLICT, "CONFLICT", message);
    }
}
