package com.inloe.poc.model;

import org.springframework.http.HttpStatus;

/** 模型配置业务异常：携带对外错误码与 HTTP 状态。 */
public class ModelProviderException extends RuntimeException {

    private final String code;
    private final HttpStatus status;

    public ModelProviderException(String code, HttpStatus status, String message) {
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

    public static ModelProviderException badRequest(String message) {
        return new ModelProviderException("MODEL_PROVIDER_INVALID", HttpStatus.BAD_REQUEST, message);
    }

    public static ModelProviderException notFound(String providerId) {
        return new ModelProviderException("MODEL_PROVIDER_NOT_FOUND", HttpStatus.NOT_FOUND,
                "模型服务商 " + providerId + " 不存在");
    }

    public static ModelProviderException conflict(String message) {
        return new ModelProviderException("MODEL_PROVIDER_CONFLICT", HttpStatus.CONFLICT, message);
    }
}
