package com.inloe.poc.video;

/** 视频知识模块异常：携带契约错误码与 HTTP 状态，由控制器统一转为 {error:{code,message}}。 */
public class VideoException extends RuntimeException {

    public static final String DISABLED = "VIDEO_DISABLED";
    public static final String NOT_FOUND = "VIDEO_NOT_FOUND";
    public static final String STATE_CONFLICT = "VIDEO_STATE_CONFLICT";
    public static final String UPLOAD_INVALID = "VIDEO_UPLOAD_INVALID";
    public static final String TOO_LARGE = "VIDEO_TOO_LARGE";
    public static final String TYPE_UNSUPPORTED = "VIDEO_TYPE_UNSUPPORTED";
    public static final String STORAGE_UNAVAILABLE = "VIDEO_STORAGE_UNAVAILABLE";
    public static final String ANALYSIS_NOT_READY = "VIDEO_ANALYSIS_NOT_READY";
    public static final String ANALYSIS_REQUIRED = "VIDEO_ANALYSIS_REQUIRED";
    public static final String ANALYSIS_CONFIRMED = "VIDEO_ANALYSIS_CONFIRMED";
    public static final String ANALYSIS_INVALID = "VIDEO_ANALYSIS_INVALID";
    public static final String KB_SYNC_NOT_FOUND = "VIDEO_KB_SYNC_NOT_FOUND";
    public static final String KB_PUSH_UNCONFIGURED = "VIDEO_KB_PUSH_UNCONFIGURED";
    public static final String KB_PUSH_FAILED = "VIDEO_KB_PUSH_FAILED";
    public static final String KB_REGISTER_INVALID = "VIDEO_KB_REGISTER_INVALID";
    public static final String KB_QIANFAN_INVALID = "VIDEO_KB_QIANFAN_INVALID";
    public static final String KB_QIANFAN_DOCUMENT_REQUIRED = "VIDEO_KB_QIANFAN_DOCUMENT_REQUIRED";
    public static final String KB_QIANFAN_DOCUMENT_INVALID = "VIDEO_KB_QIANFAN_DOCUMENT_INVALID";
    public static final String KB_QIANFAN_UNCONFIGURED = "VIDEO_KB_QIANFAN_UNCONFIGURED";
    public static final String KB_QIANFAN_SYNC_FAILED = "VIDEO_KB_QIANFAN_SYNC_FAILED";
    public static final String PROCESSING_FAILED = "VIDEO_PROCESSING_FAILED";
    public static final String QA_INVALID = "VIDEO_QA_INVALID";
    public static final String FORBIDDEN = "VIDEO_FORBIDDEN";

    private final int status;
    private final String code;

    public VideoException(int status, String code, String message) {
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

    public static VideoException badRequest(String code, String message) {
        return new VideoException(400, code, message);
    }

    public static VideoException notFound(String assetId) {
        return new VideoException(404, NOT_FOUND, "视频资产不存在或无权访问：" + assetId);
    }

    public static VideoException conflict(String message) {
        return new VideoException(409, STATE_CONFLICT, message);
    }

    public static VideoException storageUnavailable(String message) {
        return new VideoException(503, STORAGE_UNAVAILABLE, message);
    }

    public static VideoException unavailable(String code, String message) {
        return new VideoException(503, code, message);
    }

    public static VideoException failed(String code, String message) {
        return new VideoException(500, code, message);
    }
}
