package com.inloe.poc.knowledge;

import java.util.List;
import java.util.Map;

/** 千帆应用对话响应 DTO。 */
final class QianfanAppDtos {

    record AppRunResponse(
            String requestId,
            String conversationId,
            String messageId,
            String answer,
            List<Map<String, Object>> events,
            List<Map<String, Object>> references) {
    }

    private QianfanAppDtos() {
    }
}
