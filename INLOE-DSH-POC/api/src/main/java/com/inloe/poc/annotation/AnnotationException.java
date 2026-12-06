package com.inloe.poc.annotation;

import org.springframework.http.HttpStatus;

/** 标注清单业务异常：携带对外错误码与 HTTP 状态。 */
public class AnnotationException extends RuntimeException {

    private final String code;
    private final HttpStatus status;

    public AnnotationException(String code, HttpStatus status, String message) {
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

    public static AnnotationException forbidden() {
        return new AnnotationException("FORBIDDEN", HttpStatus.FORBIDDEN, "无权执行该操作");
    }

    public static AnnotationException notFound(String what) {
        return new AnnotationException("ANNOTATION_NOT_FOUND", HttpStatus.NOT_FOUND, what + "不存在");
    }

    public static AnnotationException conflict(String message) {
        return new AnnotationException("ANNOTATION_CONFLICT", HttpStatus.CONFLICT, message);
    }

    public static AnnotationException badRequest(String message) {
        return new AnnotationException("BAD_REQUEST", HttpStatus.BAD_REQUEST, message);
    }
}
