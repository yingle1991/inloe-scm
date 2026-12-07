package com.inloe.poc.data;

import org.springframework.http.HttpStatus;

/** 企业数据凭证配置异常：携带对外错误码与 HTTP 状态。 */
public class DataCredentialException extends RuntimeException {

    private final String code;
    private final HttpStatus status;

    public DataCredentialException(String code, HttpStatus status, String message) {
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

    public static DataCredentialException badRequest(String message) {
        return new DataCredentialException("DATA_CREDENTIAL_INVALID", HttpStatus.BAD_REQUEST, message);
    }

    public static DataCredentialException unavailable(String message) {
        return new DataCredentialException("DATA_CREDENTIAL_UNAVAILABLE", HttpStatus.SERVICE_UNAVAILABLE, message);
    }
}
