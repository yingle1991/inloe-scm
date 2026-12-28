package com.inloe.poc.auth;

/** 令牌登录拒绝/失败；由控制器转换为统一的 {"error":{"code","message"}} 结构。 */
public class TokenLoginException extends RuntimeException {

    private final int status;
    private final String code;

    public TokenLoginException(int status, String code, String message) {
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
