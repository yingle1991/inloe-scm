package com.inloe.poc.token;

import org.springframework.http.HttpStatus;

/** Token 计费统计业务异常：携带对外错误码与 HTTP 状态。 */
public class TokenUsageException extends RuntimeException {

    private final String code;
    private final HttpStatus status;

    public TokenUsageException(String code, HttpStatus status, String message) {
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

    public static TokenUsageException badRequest(String message) {
        return new TokenUsageException("TOKEN_USAGE_INVALID", HttpStatus.BAD_REQUEST, message);
    }

    public static TokenUsageException notFound(String message) {
        return new TokenUsageException("TOKEN_USAGE_NOT_FOUND", HttpStatus.NOT_FOUND, message);
    }
}
