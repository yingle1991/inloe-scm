package com.inloe.poc.web;

/**
 * 任务域判定：招采域任务绑定项目；sol-* 行业方案属于通用域，不绑定招采项目。
 */
final class TaskDomains {

    static final String PROCUREMENT = "procurement";
    static final String GENERAL = "general";
    static final String GENERAL_PROJECT_ID = "general";

    private TaskDomains() {
    }

    static boolean isGeneralProfile(String agentProfileOrTaskType) {
        return agentProfileOrTaskType != null
                && (agentProfileOrTaskType.startsWith("sol-") || "inloe-app-builder".equals(agentProfileOrTaskType));
    }

    /** 新任务写入哨兵项目，历史通用域任务可能仍保留原 projectId，按任务类型一并判定。 */
    static boolean isGeneralTask(String projectId, String agentProfileOrTaskType) {
        return GENERAL_PROJECT_ID.equals(projectId) || isGeneralProfile(agentProfileOrTaskType);
    }

    static String normalizeProjectId(String projectId, String agentProfile) {
        if (isGeneralProfile(agentProfile)) {
            return GENERAL_PROJECT_ID;
        }
        if (projectId == null || projectId.isBlank()) {
            throw new InvalidTaskRequestException("项目编号不能为空");
        }
        return projectId;
    }

    static String domainOf(String projectId, String agentProfileOrTaskType) {
        return isGeneralTask(projectId, agentProfileOrTaskType) ? GENERAL : PROCUREMENT;
    }

    static final class InvalidTaskRequestException extends RuntimeException {
        InvalidTaskRequestException(String message) {
            super(message);
        }
    }
}
