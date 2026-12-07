package com.inloe.poc.ask;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;

/**
 * 问数对外 DTO：会话、消息与引用都按展示需要裁剪，不暴露模型原始输出。
 */
public final class AskDtos {

    private AskDtos() {
    }

    public record CreateConversation(@Size(max = 120) String title) {
    }

    public record AskQuestion(
            @NotBlank @Size(max = 2000) String question,
            @Size(max = 64) String clientRequestId) {
    }

    public record ConversationView(
            String conversationId,
            String title,
            String lastMessageAt,
            String createdAt,
            int messageCount) {
    }

    public record MessageView(
            String messageId,
            String role,
            String content,
            String status,
            String taskId,
            List<Map<String, Object>> citations,
            List<Map<String, Object>> dataMeta,
            List<String> usedTools,
            List<String> limits,
            String errorCode,
            String createdAt) {
    }

    public record ConversationDetail(ConversationView conversation, List<MessageView> messages) {
    }

    public record AskAccepted(String conversationId, String messageId, String taskId, String state) {
    }
}
