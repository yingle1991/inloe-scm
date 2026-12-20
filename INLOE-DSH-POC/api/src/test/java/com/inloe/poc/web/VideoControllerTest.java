package com.inloe.poc.web;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inloe.poc.auth.LogoutAuditHandler;
import com.inloe.poc.auth.PilotAuthProperties;
import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.auth.SecurityConfig;
import com.inloe.poc.video.VideoDtos;
import com.inloe.poc.video.VideoException;
import com.inloe.poc.video.VideoService;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = VideoController.class)
@Import(SecurityConfig.class)
@EnableConfigurationProperties(PilotAuthProperties.class)
class VideoControllerTest {

    @Autowired
    private MockMvc mvc;

    @MockBean
    private VideoService videos;

    @MockBean
    private LogoutAuditHandler logoutAuditHandler;

    @Test
    void requiresAuthenticationForListAndPresign() throws Exception {
        mvc.perform(get("/api/videos")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/videos/uploads").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void listsVideosWithFilters() throws Exception {
        when(videos.list(any(), eq("风险"), eq("meeting"), eq("READY"), eq(20)))
                .thenReturn(Map.of("total", 1, "items", List.of(Map.of("assetId", "vid_1"))));

        mvc.perform(get("/api/videos").param("query", "风险").param("category", "meeting")
                        .param("status", "READY").param("limit", "20")
                        .with(user(principal("ADMIN"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].assetId").value("vid_1"));
    }

    @Test
    void presignUploadRejectsInvalidBodyWith400() throws Exception {
        mvc.perform(post("/api/videos/uploads").with(user(principal("SUBMITTER"))).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"filename\":\"a.mp4\",\"sizeBytes\":0,\"sha256\":\"bad\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));

        mvc.perform(post("/api/videos/uploads").with(user(principal("SUBMITTER"))).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("not-json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));
    }

    @Test
    void presignUploadReturnsUploadTarget() throws Exception {
        String sha = "a".repeat(64);
        when(videos.presignUpload(any(), any(VideoDtos.UploadRequest.class))).thenReturn(Map.of(
                "assetId", "vid_new", "method", "PUT", "uploadUrl", "http://minio.local/upload",
                "status", "UPLOADING"));

        mvc.perform(post("/api/videos/uploads").with(user(principal("SUBMITTER"))).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"filename\":\"会议.mp4\",\"sizeBytes\":1024,\"sha256\":\"" + sha
                                + "\",\"category\":\"meeting\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.assetId").value("vid_new"))
                .andExpect(jsonPath("$.uploadUrl").value("http://minio.local/upload"))
                .andExpect(jsonPath("$.status").value("UPLOADING"));
    }

    @Test
    void searchAndDetailReturnPayloads() throws Exception {
        when(videos.search(any(), eq("风险清单"), eq(null), eq(null)))
                .thenReturn(Map.of("query", "风险清单", "total", 1,
                        "matches", List.of(Map.of("assetId", "vid_1", "startTime", "01:00"))));
        when(videos.detail(any(), eq("vid_1")))
                .thenReturn(Map.of("asset", Map.of("assetId", "vid_1"), "capabilities", Map.of("canQa", true)));

        mvc.perform(get("/api/videos/search").param("q", "风险清单").with(user(principal("ANALYST"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.matches[0].startTime").value("01:00"));
        mvc.perform(get("/api/videos/vid_1").with(user(principal("ANALYST"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.asset.assetId").value("vid_1"))
                .andExpect(jsonPath("$.capabilities.canQa").value(true));
    }

    @Test
    void writeEndpointsEnforceCsrfAndDelegate() throws Exception {
        when(videos.update(any(), eq("vid_1"), any())).thenReturn(Map.of("asset", Map.of("title", "新标题")));
        when(videos.delete(any(), eq("vid_1"))).thenReturn(Map.of("assetId", "vid_1", "deleted", true));
        when(videos.reprocess(any(), eq("vid_1"))).thenReturn(Map.of("assetId", "vid_1", "status", "QUEUED"));
        when(videos.completeUpload(any(), eq("vid_1")))
                .thenReturn(Map.of("assetId", "vid_1", "status", "QUEUED"));
        when(videos.completeSubtitle(any(), eq("vid_1"), any()))
                .thenReturn(Map.of("assetId", "vid_1", "status", "QUEUED"));

        mvc.perform(patch("/api/videos/vid_1").with(user(principal("ADMIN")))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"title\":\"新标题\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(patch("/api/videos/vid_1").with(user(principal("ADMIN"))).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"title\":\"新标题\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.asset.title").value("新标题"));
        mvc.perform(delete("/api/videos/vid_1").with(user(principal("ADMIN"))).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deleted").value(true));
        mvc.perform(post("/api/videos/vid_1/reprocess").with(user(principal("ADMIN"))).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("QUEUED"));
        mvc.perform(post("/api/videos/vid_1/complete").with(user(principal("ADMIN"))).with(csrf()))
                .andExpect(status().isOk());
        mvc.perform(post("/api/videos/vid_1/subtitle/complete").with(user(principal("ADMIN"))).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("QUEUED"));
    }

    @Test
    void reviewAndKbSyncEndpointsDelegate() throws Exception {
        when(videos.saveAnalysis(any(), eq("vid_1"), any())).thenReturn(Map.of("status", "DRAFT",
                "manualRevision", 1));
        when(videos.confirmAnalysis(any(), eq("vid_1"), any())).thenReturn(Map.of("assetId", "vid_1",
                "status", "CONFIRMED"));
        when(videos.kbSync(any(), eq("vid_1"), any())).thenReturn(Map.of("syncId", "vkb_1",
                "status", "PACKAGED"));

        mvc.perform(put("/api/videos/vid_1/analysis").with(user(principal("ANALYST"))).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"summary\":\"修订摘要\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.manualRevision").value(1));
        mvc.perform(post("/api/videos/vid_1/analysis/confirm").with(user(principal("APPROVER"))).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CONFIRMED"));
        mvc.perform(post("/api/videos/vid_1/kb-sync").with(user(principal("ADMIN"))).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"mode\":\"EXPORT\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.syncId").value("vkb_1"));
    }

    @Test
    void kbSyncPackageDownloadsNdjsonAttachment() throws Exception {
        when(videos.kbSyncPackage(any(), eq("vid_1"), eq("vkb_1"))).thenReturn(Map.of(
                "syncId", "vkb_1", "assetId", "vid_1", "filename", "video-vid_1-vkb_1.jsonl",
                "content", "{\"chunkId\":\"chk_1\"}\n"));

        mvc.perform(get("/api/videos/vid_1/kb-sync/vkb_1").with(user(principal("ANALYST"))))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", containsString("video-vid_1-vkb_1.jsonl")))
                .andExpect(content().contentType("application/x-ndjson;charset=UTF-8"))
                .andExpect(content().string("{\"chunkId\":\"chk_1\"}\n"));
    }

    @Test
    void qaEndpointReturnsAnswerAndValidatesBody() throws Exception {
        when(videos.qa(any(), eq("vid_1"), any())).thenReturn(Map.of("answer", "根据视频 [01:00] 的结论",
                "generator", "EXTRACTIVE", "citations", List.of()));

        mvc.perform(post("/api/videos/vid_1/qa").with(user(principal("ANALYST"))).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"query\":\"风险清单是什么\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answer").value("根据视频 [01:00] 的结论"))
                .andExpect(jsonPath("$.generator").value("EXTRACTIVE"));
        mvc.perform(post("/api/videos/vid_1/qa").with(user(principal("ANALYST"))).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"query\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));
    }

    @Test
    void mapsDomainAndAccessErrorsToContractErrors() throws Exception {
        when(videos.detail(any(), eq("vid_missing"))).thenThrow(VideoException.notFound("vid_missing"));
        when(videos.qa(any(), eq("vid_not_ready"), any()))
                .thenThrow(new VideoException(409, VideoException.ANALYSIS_NOT_READY, "视频尚未解析完成，暂不可问答"));
        when(videos.list(any(), any(), any(), any(), any()))
                .thenThrow(new AccessDeniedException("视频知识模块仅对内部人员开放"));

        mvc.perform(get("/api/videos/vid_missing").with(user(principal("ANALYST"))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("VIDEO_NOT_FOUND"));
        mvc.perform(post("/api/videos/vid_not_ready/qa").with(user(principal("ANALYST"))).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"query\":\"问题\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("VIDEO_ANALYSIS_NOT_READY"));
        mvc.perform(get("/api/videos").with(user(principal("SUPPLIER"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("VIDEO_FORBIDDEN"))
                .andExpect(jsonPath("$.error.message").value(containsString("仅对内部人员开放")));
    }

    private static PilotUserPrincipal principal(String role) {
        return new PilotUserPrincipal("usr_" + role.toLowerCase(), "user_" + role.toLowerCase(), "x",
                "测试用户", "tenant_001", "project_001", role, true, null, "org_1", null);
    }
}
