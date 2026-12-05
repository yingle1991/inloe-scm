package com.inloe.poc.storage;

public class ObjectStorageException extends RuntimeException {

    public static final String SCOPE_DENIED = "SCOPE_DENIED";
    public static final String OBJECT_KEY_INVALID = "OBJECT_KEY_INVALID";
    public static final String OBJECT_NOT_FOUND = "OBJECT_NOT_FOUND";
    public static final String OBJECT_ACCESS_DENIED = "OBJECT_ACCESS_DENIED";
    public static final String OBJECT_TOO_LARGE = "OBJECT_TOO_LARGE";
    public static final String OBJECT_SIZE_MISMATCH = "OBJECT_SIZE_MISMATCH";
    public static final String OBJECT_CONTENT_TYPE_MISMATCH = "OBJECT_CONTENT_TYPE_MISMATCH";
    public static final String OBJECT_HASH_MISMATCH = "OBJECT_HASH_MISMATCH";

    private final String code;

    public ObjectStorageException(String code, String message) {
        super(message);
        this.code = code;
    }

    public ObjectStorageException(String code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public String code() {
        return code;
    }
}
