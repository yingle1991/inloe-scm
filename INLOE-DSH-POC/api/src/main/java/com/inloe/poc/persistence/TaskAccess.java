package com.inloe.poc.persistence;

public record TaskAccess(String tenantId, String projectId, String createdBy) {
}
