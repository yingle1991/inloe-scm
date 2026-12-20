package com.inloe.poc.knowledge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.inloe.poc.knowledge.QianfanAppDtos.AppRunResponse;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class QianfanAppClientTest {

    private final ObjectMapper json = new ObjectMapper();

    private QianfanKnowledgeProperties knowledgeProps(String baseUrl) {
        return new QianfanKnowledgeProperties(baseUrl, "ak", "sk", "proj-1", "rerank-v1",
                List.of("kb-1"), 5);
    }

    private QianfanAppClient client(String baseUrl, String appId, String apiKey,
            QianfanAppClient.Transport transport) {
        return new QianfanAppClient(knowledgeProps(baseUrl),
                new QianfanAppProperties(appId, apiKey, 30), json, transport);
    }

    @Test
    void rejectsWhenAppNotConfiguredWithoutCallingUpstream() {
        QianfanAppClient client = client("http://qf.example:9000", "app-1", "", (url, headers, body) -> {
            throw new AssertionError("未配置时不应发起请求");
        });
        assertThat(client.configured()).isFalse();
        assertThatThrownBy(() -> client.ask("查询异常合同"))
                .isInstanceOfSatisfying(QianfanAppException.class, e -> {
                    assertThat(e.code()).isEqualTo(QianfanAppException.UNAVAILABLE);
                    assertThat(e.status()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                    assertThat(e.getMessage()).contains("INLOE_QIANFAN_APP_ID");
                });
    }

    @Test
    void askCreatesConversationThenRunsAndParsesAnswerEventsAndReferences() {
        AtomicReference<String> conversationUrl = new AtomicReference<>();
        AtomicReference<String> runsUrl = new AtomicReference<>();
        AtomicReference<Map<String, String>> conversationHeaders = new AtomicReference<>();
        AtomicReference<Map<String, String>> runsHeaders = new AtomicReference<>();
        AtomicReference<String> conversationBody = new AtomicReference<>();
        AtomicReference<String> runsBody = new AtomicReference<>();
        QianfanAppClient client = client("http://qf.example:9000/", "app-1", "app-key-1",
                (url, headers, body) -> {
                    if (url.endsWith("/app/conversation")) {
                        conversationUrl.set(url);
                        conversationHeaders.set(headers);
                        conversationBody.set(body);
                        return new QianfanAppClient.Raw(200,
                                "{\"request_id\":\"req-1\",\"conversation_id\":\"conv-1\"}");
                    }
                    runsUrl.set(url);
                    runsHeaders.set(headers);
                    runsBody.set(body);
                    return new QianfanAppClient.Raw(200, """
                            {"request_id":"req-2","date":"2026-12-20T03:00:00Z","answer":"",
                             "conversation_id":"conv-1","message_id":"msg-1","is_completion":true,
                             "content":[
                               {"event_type":"thought","event_status":"done","content_type":"text","outputs":{"text":"内部思考"}},
                               {"event_type":"DatabaseAgent","event_status":"done","content_type":"text",
                                "event_code":0,"event_message":"",
                                "outputs":{"text":"信息公司异常状态合同共 12 条","code":"SELECT ...",
                                  "references":[{"title":"履约统一台账-信息公司","content":"合同 A 异常","score":0.91}]}},
                               {"event_type":"RAGAgent","event_status":"done","content_type":"text",
                                "outputs":{"text":"补充口径","references":[{"title":"知识库总览","content":"口径说明"}]}}
                             ]}
                            """);
                });

        AppRunResponse response = client.ask("信息公司异常状态合同明细");

        assertThat(conversationUrl.get()).isEqualTo("http://qf.example:9000/api/ai_apaas/v1/app/conversation");
        assertThat(conversationBody.get()).isEqualTo("{\"app_id\":\"app-1\"}");
        assertThat(runsUrl.get()).isEqualTo("http://qf.example:9000/api/ai_apaas/v1/app/conversation/runs");
        assertThat(conversationHeaders.get())
                .containsEntry("Authorization", "Bearer app-key-1")
                .containsEntry("Content-Type", "application/json");
        assertThat(runsHeaders.get()).containsEntry("Authorization", "Bearer app-key-1");
        assertThat(runsBody.get())
                .contains("\"app_id\":\"app-1\"")
                .contains("\"query\":\"信息公司异常状态合同明细\"")
                .contains("\"stream\":false")
                .contains("\"conversation_id\":\"conv-1\"");
        assertThat(response.requestId()).isEqualTo("req-2");
        assertThat(response.conversationId()).isEqualTo("conv-1");
        assertThat(response.messageId()).isEqualTo("msg-1");
        assertThat(response.answer()).contains("信息公司异常状态合同共 12 条").contains("补充口径");
        assertThat(response.answer()).doesNotContain("内部思考");
        assertThat(response.events()).hasSize(2);
        assertThat(response.events().get(0))
                .containsEntry("eventType", "DatabaseAgent")
                .containsEntry("eventStatus", "done")
                .containsEntry("eventCode", 0)
                .containsEntry("text", "信息公司异常状态合同共 12 条")
                .containsEntry("code", "SELECT ...");
        assertThat(response.references()).hasSize(2);
        assertThat(response.references().get(0))
                .containsEntry("title", "履约统一台账-信息公司")
                .containsEntry("score", "0.91");
    }

    @Test
    void mapsUpstreamAuthRateLimitAndBusinessErrors() {
        QianfanAppClient auth = client("http://qf.example:9000", "app-1", "bad-key",
                (url, headers, body) -> new QianfanAppClient.Raw(401, "{\"error\":\"unauthorized\"}"));
        assertThatThrownBy(() -> auth.ask("查询"))
                .isInstanceOfSatisfying(QianfanAppException.class, e -> {
                    assertThat(e.code()).isEqualTo(QianfanAppException.AUTH_FAILED);
                    assertThat(e.status()).isEqualTo(HttpStatus.BAD_GATEWAY);
                });

        QianfanAppClient rate = client("http://qf.example:9000", "app-1", "app-key-1",
                (url, headers, body) -> new QianfanAppClient.Raw(429, "too many requests"));
        assertThatThrownBy(() -> rate.ask("查询"))
                .isInstanceOfSatisfying(QianfanAppException.class, e -> {
                    assertThat(e.code()).isEqualTo(QianfanAppException.REJECTED);
                    assertThat(e.status()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
                });

        QianfanAppClient missingApp = client("http://qf.example:9000", "app-1", "app-key-1",
                (url, headers, body) -> new QianfanAppClient.Raw(400,
                        "{\"error_code\":336100,\"error_message\":\"app_id field missing\"}"));
        assertThatThrownBy(() -> missingApp.ask("查询"))
                .isInstanceOfSatisfying(QianfanAppException.class, e -> {
                    assertThat(e.code()).isEqualTo(QianfanAppException.REJECTED);
                    assertThat(e.getMessage()).contains("336100");
                });
    }
}
