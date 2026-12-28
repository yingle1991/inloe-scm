package com.inloe.poc.app;

/** 应用工坊业务异常：携带 HTTP 状态与稳定错误码，供 REST 与 DSH 工具通道统一转译。 */
public class AppException extends RuntimeException {

    private final int status;
    private final String code;

    public AppException(int status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public int status() {
        return status;
    }

    public String code() {
        return code;
    }

    public static AppException badRequest(String message) {
        return new AppException(400, "APP_BAD_REQUEST", message);
    }

    public static AppException notFound(long appId) {
        return new AppException(404, "APP_NOT_FOUND", "应用不存在或无权访问：" + appId);
    }

    public static AppException forbidden(String message) {
        return new AppException(403, "APP_FORBIDDEN", message);
    }

    public static AppException conflict(String code, String message) {
        return new AppException(409, code, message);
    }

    public static AppException deployFailed(String message) {
        return new AppException(502, "APP_DEPLOY_FAILED", message);
    }
}
