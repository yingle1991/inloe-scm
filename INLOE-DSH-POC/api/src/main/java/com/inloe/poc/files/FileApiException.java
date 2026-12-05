package com.inloe.poc.files;

/**
 * 文件直传接口的业务错误：带 HTTP 状态与稳定错误码，由控制器统一输出 JSON。
 */
public class FileApiException extends RuntimeException {

    private final int status;
    private final String code;

    public FileApiException(int status, String code, String message) {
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
}
