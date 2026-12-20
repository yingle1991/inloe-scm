package com.inloe.poc.video;

import com.inloe.poc.bid.tools.BidTool;
import com.inloe.poc.bid.tools.BidToolContext;
import com.inloe.poc.bid.tools.BidToolException;
import com.inloe.poc.bid.tools.BidToolLevel;
import com.inloe.poc.bid.tools.BidToolParam;
import com.inloe.poc.bid.tools.BidToolSpec;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 视频知识检索（T1）：跨视频检索切片/转写/关键帧，返回带视频时间点的命中，只读。 */
@Component
public class VideoSearchTool implements BidTool {

    private final VideoService service;
    private final BidToolSpec spec;

    public VideoSearchTool(VideoService service) {
        this.service = service;
        this.spec = new BidToolSpec("inloe_video_search", "视频知识检索", BidToolLevel.T1,
                "按关键词/问题在可见视频的知识切片、转写片段与关键帧 OCR/画面理解中检索，"
                        + "返回命中的视频 assetId、标题、引用片段与起止时间点（startMs/endMs/startTime）。只读。",
                List.of(
                        BidToolParam.string("query", true, "检索关键词或问题，最长 1024 字符"),
                        BidToolParam.string("assetId", false, "限定在某个视频内检索；缺省跨全部可见视频"),
                        BidToolParam.integer("limit", false, "返回条数 1..50，默认 12")));
    }

    @Override
    public BidToolSpec spec() {
        return spec;
    }

    @Override
    public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
        String query = params.get("query") instanceof String s ? s : null;
        if (query == null || query.isBlank()) {
            throw BidToolException.badParam("inloe_video_search.query 不能为空");
        }
        String assetId = params.get("assetId") instanceof String s && !s.isBlank() ? s.trim() : null;
        Integer limit = params.get("limit") instanceof Number n ? n.intValue() : null;
        if (limit != null && (limit < 1 || limit > 50)) {
            throw BidToolException.badParam("inloe_video_search.limit 取值范围 1..50");
        }
        try {
            return service.search(service.viewerFor(context), query, assetId, limit == null ? 12 : limit);
        } catch (RuntimeException e) {
            throw VideoToolErrors.map(e);
        }
    }
}
