package com.inloe.poc.storage;

/**
 * 对象键规范：{tenantId}/{projectId}/{taskId}/{fileId}；未建任务时使用 _incoming 前缀。
 * 只允许当前租户/项目前缀，拒绝穿越与空段，防止跨租户引用。
 */
public final class ObjectKeys {

    public static final String INCOMING_SEGMENT = "_incoming";
    public static final String SUPPLIER_SEGMENT = "_supplier";
    public static final String ISSUER_SEGMENT = "_issuer";

    private ObjectKeys() {}

    /** 供应商内部资料键：{tenantId}/_supplier/materials/{materialId}，不暴露主体名。 */
    public static String supplierKey(String tenantId, String materialId) {
        requireSegment("tenantId", tenantId);
        requireSegment("materialId", materialId);
        return String.join("/", tenantId, SUPPLIER_SEGMENT, "materials", materialId);
    }

    /** 校验 key 属于该租户的供应商资料域。 */
    public static String requireSupplierScoped(String tenantId, String key) {
        requireSegment("tenantId", tenantId);
        if (key == null || key.isBlank()) {
            throw new ObjectStorageException("OBJECT_KEY_INVALID", "对象键为空");
        }
        if (key.startsWith("/") || key.contains("..") || key.contains("//") || key.contains("\\")) {
            throw new ObjectStorageException("OBJECT_KEY_INVALID", "对象键非法：" + key);
        }
        String prefix = tenantId + "/" + SUPPLIER_SEGMENT + "/";
        if (!key.startsWith(prefix) || key.length() == prefix.length()) {
            throw new ObjectStorageException("SCOPE_DENIED", "对象键不在当前租户供应商资料范围：" + key);
        }
        return key;
    }

    /** 招标侧审查原件键：{tenantId}/_issuer/{reviewId}/{documentId}，原件与哈希留痕对应。 */
    public static String issuerKey(String tenantId, String reviewId, String documentId) {
        requireSegment("tenantId", tenantId);
        requireSegment("reviewId", reviewId);
        requireSegment("documentId", documentId);
        return String.join("/", tenantId, ISSUER_SEGMENT, reviewId, documentId);
    }

    /** 校验 key 属于该租户的招标侧审查原件域。 */
    public static String requireIssuerScoped(String tenantId, String key) {
        requireSegment("tenantId", tenantId);
        if (key == null || key.isBlank()) {
            throw new ObjectStorageException("OBJECT_KEY_INVALID", "对象键为空");
        }
        if (key.startsWith("/") || key.contains("..") || key.contains("//") || key.contains("\\")) {
            throw new ObjectStorageException("OBJECT_KEY_INVALID", "对象键非法：" + key);
        }
        String prefix = tenantId + "/" + ISSUER_SEGMENT + "/";
        if (!key.startsWith(prefix) || key.length() == prefix.length()) {
            throw new ObjectStorageException("SCOPE_DENIED", "对象键不在当前租户招标侧审查范围：" + key);
        }
        return key;
    }

    public static String taskKey(String tenantId, String projectId, String taskId, String fileId) {
        requireSegment("tenantId", tenantId);
        requireSegment("projectId", projectId);
        requireSegment("taskId", taskId);
        requireSegment("fileId", fileId);
        return String.join("/", tenantId, projectId, taskId, fileId);
    }

    public static String incomingKey(String tenantId, String projectId, String fileId) {
        requireSegment("tenantId", tenantId);
        requireSegment("projectId", projectId);
        requireSegment("fileId", fileId);
        return String.join("/", tenantId, projectId, INCOMING_SEGMENT, fileId);
    }

    /** 校验 key 属于该租户/项目，否则抛 {@link ObjectStorageException#SCOPE_DENIED}。 */
    public static String requireScoped(String tenantId, String projectId, String key) {
        requireSegment("tenantId", tenantId);
        requireSegment("projectId", projectId);
        if (key == null || key.isBlank()) {
            throw new ObjectStorageException("OBJECT_KEY_INVALID", "对象键为空");
        }
        if (key.startsWith("/") || key.contains("..") || key.contains("//") || key.contains("\\")) {
            throw new ObjectStorageException("OBJECT_KEY_INVALID", "对象键非法：" + key);
        }
        String prefix = tenantId + "/" + projectId + "/";
        if (!key.startsWith(prefix) || key.length() == prefix.length()) {
            throw new ObjectStorageException("SCOPE_DENIED", "对象键不在当前租户/项目范围：" + key);
        }
        return key;
    }

    private static void requireSegment(String name, String value) {
        if (value == null || value.isBlank() || value.contains("/") || value.contains("..") || value.contains("\\")) {
            throw new ObjectStorageException("OBJECT_KEY_INVALID", name + " 非法：" + value);
        }
    }
}
