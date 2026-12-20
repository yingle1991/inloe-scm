package com.inloe.poc.video;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.inloe.poc.bid.tools.BidTool;
import com.inloe.poc.bid.tools.BidToolContext;
import com.inloe.poc.bid.tools.BidToolException;
import com.inloe.poc.bid.tools.BidToolLevel;
import com.inloe.poc.bid.tools.BidToolRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

class VideoToolsTest {

    private final VideoService service = mock(VideoService.class);
    private final VideoService.Viewer agentViewer = new VideoService.Viewer("tenant_001", "project_001",
            null, "tool:task_001", "tool:task_001", "数字员工", "ANALYST", "AGENT", true, Set.of());
    private final BidToolContext context = new BidToolContext("tenant_001", "project_001", "task_001", "viewer");
    private final VideoListTool listTool = new VideoListTool(service);
    private final VideoGetTool getTool = new VideoGetTool(service);
    private final VideoSearchTool searchTool = new VideoSearchTool(service);
    private final VideoQaTool qaTool = new VideoQaTool(service);

    @BeforeEach
    void setUp() {
        when(service.viewerFor(any(BidToolContext.class))).thenReturn(agentViewer);
    }

    @Test
    void registersFourReadOnlyT1Tools() {
        List<BidTool> tools = new ArrayList<>(List.of(listTool, getTool, searchTool, qaTool));
        BidToolRegistry registry = new BidToolRegistry(tools);

        Map<String, Object> schema = registry.schema();
        assertThat(schema.get("toolCount")).isEqualTo(4);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> registered = (List<Map<String, Object>>) schema.get("tools");
        assertThat(registered).extracting(t -> t.get("name"))
                .containsExactlyInAnyOrder("inloe_video_list", "inloe_video_get", "inloe_video_search",
                        "inloe_video_qa");
        assertThat(tools).allSatisfy(tool -> {
            assertThat(tool.spec().level()).isEqualTo(BidToolLevel.T1);
            assertThat(tool.spec().level().minRole()).isEqualTo("viewer");
            assertThat(tool.spec().description()).contains("只读");
        });
    }

    @Test
    void listToolDelegatesWithDefaultLimitAndValidatesRange() {
        when(service.listForTool(agentViewer, "风险", "meeting", "READY", 20))
                .thenReturn(Map.of("total", 1, "items", List.of(Map.of("assetId", "vid_1"))));

        Map<String, Object> result = listTool.execute(context, Map.of(
                "query", "风险", "category", "meeting", "status", "READY"));

        assertThat(result).containsEntry("total", 1);
        verify(service).listForTool(agentViewer, "风险", "meeting", "READY", 20);

        assertThatThrownBy(() -> listTool.execute(context, Map.of("limit", 0)))
                .isInstanceOfSatisfying(BidToolException.class, e -> {
                    assertThat(e.status()).isEqualTo(400);
                    assertThat(e.code()).isEqualTo(BidToolException.PARAM_INVALID);
                });
        assertThatThrownBy(() -> listTool.execute(context, Map.of("limit", 101)))
                .isInstanceOf(BidToolException.class);
    }

    @Test
    void getToolRequiresAssetIdAndMapsNotFound() {
        when(service.describeForTool(agentViewer, "vid_1")).thenReturn(Map.of("asset", Map.of("assetId", "vid_1")));
        assertThat(getTool.execute(context, Map.of("assetId", " vid_1 "))).containsKey("asset");
        verify(service).describeForTool(agentViewer, "vid_1");

        assertThatThrownBy(() -> getTool.execute(context, Map.of("assetId", " ")))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.PARAM_INVALID));

        when(service.describeForTool(agentViewer, "vid_missing"))
                .thenThrow(new VideoException(404, VideoException.NOT_FOUND, "视频资产不存在或无权访问：vid_missing"));
        assertThatThrownBy(() -> getTool.execute(context, Map.of("assetId", "vid_missing")))
                .isInstanceOfSatisfying(BidToolException.class, e -> {
                    assertThat(e.status()).isEqualTo(404);
                    assertThat(e.code()).isEqualTo(VideoException.NOT_FOUND);
                });
    }

    @Test
    void searchToolValidatesQueryAndLimit() {
        when(service.search(agentViewer, "风险清单", null, 12))
                .thenReturn(Map.of("query", "风险清单", "total", 0, "matches", List.of()));

        assertThat(searchTool.execute(context, Map.of("query", "风险清单"))).containsEntry("total", 0);
        verify(service).search(agentViewer, "风险清单", null, 12);

        assertThatThrownBy(() -> searchTool.execute(context, Map.of("query", " ")))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.PARAM_INVALID));
        assertThatThrownBy(() -> searchTool.execute(context, Map.of("query", "风险", "limit", 51)))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.PARAM_INVALID));
    }

    @Test
    void qaToolValidatesParamsAndMapsBusinessErrors() {
        when(service.qa(eq(agentViewer), eq("vid_1"), any(VideoDtos.QaRequest.class)))
                .thenReturn(Map.of("answer", "答案", "citations", List.of()));

        Map<String, Object> result = qaTool.execute(context,
                Map.of("query", "风险清单是什么", "assetId", "vid_1", "topK", 4, "useQianfan", false));
        assertThat(result).containsEntry("answer", "答案");

        assertThatThrownBy(() -> qaTool.execute(context, Map.of("query", "q")))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.PARAM_INVALID));
        assertThatThrownBy(() -> qaTool.execute(context, Map.of("query", "q", "assetId", "vid_1", "topK", 13)))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.PARAM_INVALID));

        when(service.qa(eq(agentViewer), eq("vid_2"), any(VideoDtos.QaRequest.class)))
                .thenThrow(new VideoException(409, VideoException.ANALYSIS_NOT_READY, "视频尚未解析完成，暂不可问答"));
        assertThatThrownBy(() -> qaTool.execute(context, Map.of("query", "q", "assetId", "vid_2")))
                .isInstanceOfSatisfying(BidToolException.class, e -> {
                    assertThat(e.status()).isEqualTo(409);
                    assertThat(e.code()).isEqualTo(VideoException.ANALYSIS_NOT_READY);
                });
    }

    @Test
    void mapsAccessDeniedToForbiddenAndUnexpectedToFailed() {
        org.mockito.Mockito.doThrow(new AccessDeniedException("视频知识模块仅对内部人员开放"))
                .when(service).listForTool(any(), any(), any(), any(), anyInt());
        assertThatThrownBy(() -> listTool.execute(context, Map.of()))
                .isInstanceOfSatisfying(BidToolException.class, e -> {
                    assertThat(e.status()).isEqualTo(403);
                    assertThat(e.code()).isEqualTo(BidToolException.FORBIDDEN);
                });

        org.mockito.Mockito.doThrow(new IllegalStateException("boom"))
                .when(service).listForTool(any(), any(), any(), any(), anyInt());
        assertThatThrownBy(() -> listTool.execute(context, Map.of()))
                .isInstanceOfSatisfying(BidToolException.class, e -> {
                    assertThat(e.status()).isEqualTo(500);
                    assertThat(e.code()).isEqualTo(BidToolException.EXEC_FAILED);
                });
    }
}
