package com.inloe.poc.web;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.inloe.poc.auth.AuthTokenService;
import com.inloe.poc.auth.LogoutAuditHandler;
import com.inloe.poc.auth.PilotAuthProperties;
import com.inloe.poc.auth.SecurityConfig;
import com.inloe.poc.notice.NoticeMcpProperties;
import com.inloe.poc.notice.NoticeMcpService;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = NoticeMcpController.class)
@Import(SecurityConfig.class)
@EnableConfigurationProperties({PilotAuthProperties.class, NoticeMcpProperties.class})
@TestPropertySource(properties = "inloe.notice-mcp.token=test-notice-mcp-token")
class NoticeMcpControllerTest {

    private static final String TOKEN = "test-notice-mcp-token";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper json;

    @MockBean
    private NoticeMcpService service;

    @MockBean
    private LogoutAuditHandler logoutAuditHandler;

    @MockBean
    private AuthTokenService authTokenService;

    @Test
    void healthIsPublicAndDoesNotExposeToken() throws Exception {
        mvc.perform(get("/mcp/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.service").value("inloe-notice"))
                .andExpect(jsonPath("$.transport").value("streamable-http"))
                .andExpect(jsonPath("$.configured").value(true))
                .andExpect(jsonPath("$.tools[0]").value("search_notice_articles"));
    }

    @Test
    void getEndpointReturns405WithAllowHeader() throws Exception {
        mvc.perform(get("/mcp"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().string(HttpHeaders.ALLOW, "POST"))
                .andExpect(jsonPath("$.error.code").value("METHOD_NOT_ALLOWED"));
    }

    @Test
    void postWithoutOrWithWrongBearerReturns401() throws Exception {
        String body = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}";
        mvc.perform(post("/mcp").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, containsString("Bearer")))
                .andExpect(jsonPath("$.error.code").value("NOTICE_MCP_UNAUTHORIZED"));
        mvc.perform(post("/mcp").header(HttpHeaders.AUTHORIZATION, "Bearer wrong-token")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("NOTICE_MCP_UNAUTHORIZED"));
    }

    @Test
    void csrfIsIgnoredForMcpAndInitializeEchoesProtocol() throws Exception {
        mvc.perform(post("/mcp").header(HttpHeaders.AUTHORIZATION, "Bearer " + TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\","
                                + "\"params\":{\"protocolVersion\":\"2025-03-26\"}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.jsonrpc").value("2.0"))
                .andExpect(jsonPath("$.id").value(1))
                .andExpect(jsonPath("$.result.protocolVersion").value("2025-03-26"))
                .andExpect(jsonPath("$.result.serverInfo.name").value("inloe-notice"))
                .andExpect(jsonPath("$.result.capabilities.tools.listChanged").value(false));

        mvc.perform(post("/mcp").header(HttpHeaders.AUTHORIZATION, "Bearer " + TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"initialize\",\"params\":{}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.protocolVersion").value("2025-06-18"));
    }

    @Test
    void notificationsReturn202AndPingAndUnknownMethodsWork() throws Exception {
        mvc.perform(post("/mcp").header(HttpHeaders.AUTHORIZATION, "Bearer " + TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}"))
                .andExpect(status().isAccepted());

        mvc.perform(post("/mcp").header(HttpHeaders.AUTHORIZATION, "Bearer " + TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jsonrpc\":\"2.0\",\"id\":\"p\",\"method\":\"ping\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value("p"))
                .andExpect(jsonPath("$.result").isEmpty());

        mvc.perform(post("/mcp").header(HttpHeaders.AUTHORIZATION, "Bearer " + TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"resources/list\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.error.code").value(-32601));
    }

    @Test
    void malformedAndEmptyBodiesReturnParseError() throws Exception {
        mvc.perform(post("/mcp").header(HttpHeaders.AUTHORIZATION, "Bearer " + TOKEN)
                        .contentType(MediaType.APPLICATION_JSON).content("{bad"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value(-32700));
        mvc.perform(post("/mcp").header(HttpHeaders.AUTHORIZATION, "Bearer " + TOKEN)
                        .contentType(MediaType.APPLICATION_JSON).content(""))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value(-32700));
    }

    @Test
    void toolsListReturnsServiceTools() throws Exception {
        when(service.tools()).thenReturn(List.of(Map.of("name", "search_notice_articles",
                "description", "检索", "inputSchema", Map.of("type", "object"))));

        mvc.perform(post("/mcp").header(HttpHeaders.AUTHORIZATION, "Bearer " + TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"tools/list\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.tools[0].name").value("search_notice_articles"));
    }

    @Test
    void toolsCallReturnsTextContentAndMapsErrors() throws Exception {
        when(service.search(any())).thenReturn(Map.of(
                "status", "ok", "total", 3, "items", List.of(Map.of("id", 9))));
        when(service.listTags(any()))
                .thenThrow(new NoticeMcpService.NoticeMcpException("INVALID_ARGUMENT", "不支持参数"));

        mvc.perform(post("/mcp").header(HttpHeaders.AUTHORIZATION, "Bearer " + TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"tools/call\",\"params\":{"
                                + "\"name\":\"search_notice_articles\",\"arguments\":{\"keyword\":\"光伏\"}}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.isError").value(false))
                .andExpect(jsonPath("$.result.content[0].type").value("text"))
                .andExpect(jsonPath("$.result.content[0].text", containsString("\"total\":3")));

        mvc.perform(post("/mcp").header(HttpHeaders.AUTHORIZATION, "Bearer " + TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jsonrpc\":\"2.0\",\"id\":6,\"method\":\"tools/call\",\"params\":{"
                                + "\"name\":\"list_notice_tags\",\"arguments\":{\"bad\":true}}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.isError").value(true))
                .andExpect(jsonPath("$.result.content[0].text", containsString("INVALID_ARGUMENT")));

        mvc.perform(post("/mcp").header(HttpHeaders.AUTHORIZATION, "Bearer " + TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"tools/call\",\"params\":{"
                                + "\"name\":\"no_such_tool\",\"arguments\":{}}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.error.code").value(-32602));
    }

    @Test
    void repeatedSameToolCallIsShortCircuited() throws Exception {
        when(service.search(any())).thenReturn(Map.of("status", "ok", "total", 1));
        String body = "{\"jsonrpc\":\"2.0\",\"id\":10,\"method\":\"tools/call\",\"params\":{"
                + "\"name\":\"search_notice_articles\",\"arguments\":{\"keyword\":\"重复熔断测试\",\"limit\":10}}}";
        for (int i = 1; i <= 4; i++) {
            mvc.perform(post("/mcp").header(HttpHeaders.AUTHORIZATION, "Bearer " + TOKEN)
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.result.isError").value(false));
        }
        mvc.perform(post("/mcp").header(HttpHeaders.AUTHORIZATION, "Bearer " + TOKEN)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.isError").value(true))
                .andExpect(jsonPath("$.result.content[0].text", containsString("REPEATED_CALL_BLOCKED")))
                .andExpect(jsonPath("$.result.content[0].text", containsString("请立即停止调用任何工具")));
    }

    @Test
    void unconfiguredTokenReturns503() {
        NoticeMcpController controller = new NoticeMcpController(
                service, new NoticeMcpProperties("", 10, 50, 2000, 6000, 20000), json);
        ResponseEntity<?> response = controller.rpc("Bearer anything", "{}");
        org.assertj.core.api.Assertions.assertThat(response.getStatusCode())
                .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    }
}
