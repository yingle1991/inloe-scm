package com.inloe.poc.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inloe.poc.auth.AuthTokenService;
import com.inloe.poc.auth.LogoutAuditHandler;
import com.inloe.poc.auth.PilotAuthProperties;
import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.auth.SecurityConfig;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = InloeCompatController.class)
@Import({SecurityConfig.class})
@EnableConfigurationProperties(PilotAuthProperties.class)
class InloeCompatControllerTest {

    @Autowired
    private MockMvc mvc;

    @MockBean
    private UserMemoryStore memories;

    @MockBean
    private AuthTokenService tokenService;

    @MockBean
    private LogoutAuditHandler logoutAuditHandler;

    @Test
    void healthIsAnonymous() throws Exception {
        mvc.perform(get("/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.service").value("inloe-api"));
    }

    @Test
    void memoryRequiresAuthenticationWithJsonError() throws Exception {
        mvc.perform(get("/memory/v1/get"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("AUTH_REQUIRED"));
    }

    @Test
    void getMemoryReturnsCurrentUserEntriesInSnakeCase() throws Exception {
        UserMemoryStore.Memory memory = new UserMemoryStore.Memory(true, List.of(
                new UserMemoryStore.Entry("m1", "偏好简洁回答", "manual",
                        "2026-12-30T10:00:00", "2026-12-30T10:00:00"),
                new UserMemoryStore.Entry("m2", "常看招采公告", "auto",
                        "2026-12-30T10:01:00", "2026-12-30T10:02:00")));
        when(memories.get("tenant_001", "usr_admin")).thenReturn(memory);

        mvc.perform(get("/memory/v1/get").with(user(principal("ADMIN"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.entries.length()").value(2))
                .andExpect(jsonPath("$.entries[0].id").value("m1"))
                .andExpect(jsonPath("$.entries[0].source").value("manual"))
                .andExpect(jsonPath("$.entries[0].created_at").value("2026-12-30T10:00:00"))
                .andExpect(jsonPath("$.entries[1].source").value("auto"))
                .andExpect(jsonPath("$.entries[1].updated_at").value("2026-12-30T10:02:00"));
    }

    @Test
    void bearerSetMemorySkipsCsrfAndTrimsEntries() throws Exception {
        PilotUserPrincipal admin = principal("ADMIN");
        when(tokenService.authenticate("test-token")).thenReturn(new AuthTokenService.TokenAuth(
                admin, List.of("*"), 3600L, Instant.parse("2026-12-30T12:00:00Z")));
        when(memories.save(eq("tenant_001"), eq("usr_admin"), eq("tester"), eq(true), anyList()))
                .thenAnswer(invocation -> new UserMemoryStore.Memory(
                        true, invocation.getArgument(4)));

        mvc.perform(post("/memory/v1/set")
                        .header("Authorization", "Bearer test-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true,\"entries\":["
                                + "{\"id\":\"m1\",\"text\":\"  偏好简洁回答  \",\"source\":\"manual\"},"
                                + "{\"text\":\"   \",\"source\":\"auto\"},"
                                + "{\"text\":\"常看招采公告\",\"source\":\"auto\"}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<UserMemoryStore.Entry>> entries = ArgumentCaptor.forClass(List.class);
        verify(memories).save(eq("tenant_001"), eq("usr_admin"), eq("tester"), eq(true),
                entries.capture());
        assertThat(entries.getValue()).hasSize(2);
        assertThat(entries.getValue().get(0))
                .extracting(UserMemoryStore.Entry::id, UserMemoryStore.Entry::text,
                        UserMemoryStore.Entry::source)
                .containsExactly("m1", "偏好简洁回答", "manual");
        assertThat(entries.getValue().get(1))
                .extracting(UserMemoryStore.Entry::id, UserMemoryStore.Entry::text,
                        UserMemoryStore.Entry::source)
                .containsExactly("", "常看招采公告", "auto");
    }

    @Test
    void setMemoryRejectsMissingEnabledAndInvalidPayload() throws Exception {
        mvc.perform(post("/memory/v1/set")
                        .with(user(principal("ADMIN")))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"entries\":[]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.error.message").value("enabled 应为布尔值"));

        mvc.perform(post("/memory/v1/set")
                        .with(user(principal("ADMIN")))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.message").value("entries 应为数组"));

        mvc.perform(post("/memory/v1/set")
                        .with(user(principal("ADMIN")))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true,\"entries\":[null]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.message").value("记忆条目格式无效"));
        verify(memories, never()).save(eq("tenant_001"), eq("usr_admin"), eq("tester"),
                anyBoolean(), anyList());
    }

    @Test
    void setMemoryEnforcesLimits() throws Exception {
        String tooLongText = "记".repeat(501);
        mvc.perform(post("/memory/v1/set")
                        .with(user(principal("ADMIN")))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true,\"entries\":[{\"text\":\"" + tooLongText + "\"}]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.message").value("单条记忆最长 500 字"));

        mvc.perform(post("/memory/v1/set")
                        .with(user(principal("ADMIN")))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true,\"entries\":["
                                + "{\"id\":\"dup\",\"text\":\"a\"},{\"id\":\"dup\",\"text\":\"b\"}]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.message").value("记忆条目 id 重复"));

        StringBuilder entries = new StringBuilder();
        for (int i = 0; i < 51; i++) {
            if (i > 0) {
                entries.append(',');
            }
            entries.append("{\"text\":\"条目").append(i).append("\"}");
        }
        mvc.perform(post("/memory/v1/set")
                        .with(user(principal("ADMIN")))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true,\"entries\":[" + entries + "]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.message").value("记忆条目最多 50 条"));
        verify(memories, never()).save(eq("tenant_001"), eq("usr_admin"), eq("tester"),
                anyBoolean(), anyList());
    }

    @Test
    void clearMemoryKeepsEmptyState() throws Exception {
        when(memories.clear("tenant_001", "usr_admin"))
                .thenReturn(new UserMemoryStore.Memory(true, new ArrayList<>()));

        mvc.perform(post("/memory/v1/clear")
                        .with(user(principal("ADMIN")))
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.entries.length()").value(0));
        verify(memories).clear("tenant_001", "usr_admin");
    }

    @Test
    void managedAndPackagesReturnEmptyCompatibleShapes() throws Exception {
        mvc.perform(get("/managed/v1/get?app=inloe").with(user(principal("ADMIN"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.app").value("inloe"))
                .andExpect(jsonPath("$.managed").value(false))
                .andExpect(jsonPath("$.sections.length()").value(0));

        mvc.perform(get("/packages/v1/list").with(user(principal("ADMIN"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.packages.length()").value(0));
    }

    private static PilotUserPrincipal principal(String role) {
        return new PilotUserPrincipal("usr_" + role.toLowerCase(), "tester", "hash", "测试用户",
                "tenant_001", "project_001", role, true, (Instant) null);
    }
}
