package com.inloe.poc.web;

import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.inloe.poc.bid.tools.BidTool;
import com.inloe.poc.bid.tools.BidToolContext;
import com.inloe.poc.bid.tools.BidToolDispatcher;
import com.inloe.poc.bid.tools.BidToolLevel;
import com.inloe.poc.bid.tools.BidToolParam;
import com.inloe.poc.bid.tools.BidToolRegistry;
import com.inloe.poc.bid.tools.BidToolSpec;
import com.inloe.poc.bid.tools.BidToolValidator;
import com.inloe.poc.bid.tools.InternalTokenService;
import com.inloe.poc.config.InternalApiProperties;
import com.inloe.poc.persistence.TaskPersistence;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class InternalBidToolControllerTest {

    private final InternalTokenService tokens =
            new InternalTokenService(new ObjectMapper(), new InternalApiProperties("controller-secret", 60));

    private final BidTool echo = new BidTool() {
        private final BidToolSpec spec = new BidToolSpec("echo_tool", "回声", BidToolLevel.T1, "回显参数",
                List.of(BidToolParam.string("text", true, "文本")));

        @Override
        public BidToolSpec spec() {
            return spec;
        }

        @Override
        public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
            return Map.of("echo", params.get("text"));
        }
    };

    private final BidToolDispatcher dispatcher = new BidToolDispatcher(
            new BidToolRegistry(List.of(echo)), new BidToolValidator(), tokens, mock(TaskPersistence.class));

    private final MockMvc mvc =
            MockMvcBuilders.standaloneSetup(new InternalBidToolController(dispatcher)).build();

    private String token(String role) {
        return "Bearer " + tokens.mint("tenant_001", "project_001", "task_001", role, Duration.ofMinutes(5));
    }

    @Test
    void schemaRequiresToken() throws Exception {
        mvc.perform(get("/internal/bid/tools/schema"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("INTERNAL_TOKEN_MISSING"));
    }

    @Test
    void schemaReturnsDeclaredTools() throws Exception {
        mvc.perform(get("/internal/bid/tools/schema").header("Authorization", token("viewer")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.schemaVersion").value("bid-tools/v1"))
                .andExpect(jsonPath("$.tools[0].name").value("echo_tool"));
    }

    @Test
    void unknownToolReturns404ErrorBody() throws Exception {
        mvc.perform(post("/internal/bid/tools/drop_table")
                        .header("Authorization", token("admin"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("BID_TOOL_NOT_FOUND"));
    }

    @Test
    void invokeReturnsResultAndRejectsUnknownParam() throws Exception {
        mvc.perform(post("/internal/bid/tools/echo_tool")
                        .header("Authorization", token("viewer"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"params\":{\"text\":\"hello\"}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tool").value("echo_tool"))
                .andExpect(jsonPath("$.result.echo").value("hello"));

        mvc.perform(post("/internal/bid/tools/echo_tool")
                        .header("Authorization", token("viewer"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"params\":{\"sql\":\"drop table bid_clause\"}}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("BID_TOOL_PARAM_UNKNOWN"));
    }

    @Test
    void expiredTokenReturns401() throws Exception {
        String expired = "Bearer " + tokens.mint("tenant_001", "project_001", "task_001", "viewer",
                Duration.ofSeconds(-120));
        mvc.perform(get("/internal/bid/tools/schema").header("Authorization", expired))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("INTERNAL_TOKEN_EXPIRED"));
    }
}
