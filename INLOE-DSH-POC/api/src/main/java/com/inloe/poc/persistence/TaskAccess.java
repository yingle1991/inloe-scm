package com.inloe.poc.persistence;

/** 任务归属：orgId 为创建时所属组织，数据可见性按组织判定。 */
public record TaskAccess(String tenantId, String projectId, String createdBy, String orgId) {

    public TaskAccess(String tenantId, String projectId, String createdBy) {
        this(tenantId, projectId, createdBy, null);
    }
}
