package com.inloe.poc.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inloe.poc.auth.LogoutAuditHandler;
import com.inloe.poc.auth.PilotAuthProperties;
import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.auth.SecurityConfig;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.KnowledgeBaseListResponse;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.KnowledgeBaseView;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.QueryResponse;
import com.inloe.poc.knowledge.QianfanKnowledgeException;
import com.inloe.poc.knowledge.QianfanKnowledgeService;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = QianfanKnowledgeController.class)
@Import(SecurityConfig.class)
@EnableConfigurationProperties(PilotAuthProperties.class)
class QianfanKnowledgeControllerTest {

    @Autowired
    private MockMvc mvc;

    @MockBean
    private QianfanKnowledgeService service;

    @MockBean
    private LogoutAuditHandler logoutAuditHandler;

    @Test
    void analystCanListKnowledgeBases() throws Exception {
        when(service.list(any(), eq(null), eq(1), eq(10))).thenReturn(
                new KnowledgeBaseListResponse("proj-1", 1, 10, 1,
                        List.of(new KnowledgeBaseView("kb-1", "招标制度", "制度汇编",
                                "2026-07-14T09:51:15Z"))));

        mvc.perform(get("/api/knowledge-bases").with(user(principal("ANALYST"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.projectId").value("proj-1"))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value("kb-1"));
    }

    @Test
    void submitterIsForbiddenFromListing() throws Exception {
        when(service.list(any(), any(), any(), any()))
                .thenThrow(new AccessDeniedException("知识库检索仅对分析岗开放"));

        mvc.perform(get("/api/knowledge-bases").with(user(principal("SUBMITTER"))))
                .andExpect(status().isForbidden());
    }

    @Test
    void queryRequiresCsrf() throws Exception {
        mvc.perform(post("/api/knowledge-bases/query")
                        .with(user(principal("ANALYST")))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"投标保证金比例\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void analystCanQueryKnowledgeBase() throws Exception {
        when(service.query(any(), any())).thenReturn(new QueryResponse(
                "proj-1", "hybrid", List.of("kb-1"), "rerank-v1", 1, List.of()));

        mvc.perform(post("/api/knowledge-bases/query")
                        .with(user(principal("ANALYST")))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"投标保证金比例\",\"knowledgebaseIds\":[\"kb-1\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.type").value("hybrid"))
                .andExpect(jsonPath("$.totalCount").value(1))
                .andExpect(jsonPath("$.knowledgebaseIds[0]").value("kb-1"));
    }

    @Test
    void blankQueryIsRejected() throws Exception {
        mvc.perform(post("/api/knowledge-bases/query")
                        .with(user(principal("ANALYST")))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"  \"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void mapsQianfanErrorsToUnifiedErrorBody() throws Exception {
        when(service.query(any(), any())).thenThrow(new QianfanKnowledgeException(
                QianfanKnowledgeException.UNAVAILABLE, HttpStatus.SERVICE_UNAVAILABLE,
                "千帆知识库通道未配置"));

        mvc.perform(post("/api/knowledge-bases/query")
                        .with(user(principal("ANALYST")))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"投标保证金比例\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error.code").value("QIANFAN_KB_UNAVAILABLE"));
    }

    private static PilotUserPrincipal principal(String role) {
        return new PilotUserPrincipal("usr_test", "tester", "hash", "测试用户",
                "tenant_001", "project_001", role, true, (Instant) null);
    }
}
