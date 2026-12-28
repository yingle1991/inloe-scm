package com.inloe.poc.auth;

import org.springframework.security.core.Authentication;

/** 登录来源：用于区分浏览器登录与 API 令牌登录的审计及旁路处理。 */
public enum LoginSource {
    FORM_LOGIN("form-login"),
    API_TOKEN("api-token");

    private final String value;

    LoginSource(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }

    public static LoginSource of(Authentication authentication) {
        if (authentication != null && authentication.getDetails() instanceof LoginSource source) {
            return source;
        }
        return FORM_LOGIN;
    }
}
