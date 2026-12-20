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

/** 视频知识列表（T1）：按租户与组织范围列出可见视频资产及解析状态，只读。 */
@Component
public class VideoListTool implements BidTool {

    private final VideoService service;
    private final BidToolSpec spec;

    public VideoListTool(VideoService service) {
        this.service = service;
        this.spec = new BidToolSpec("inloe_video_list", "视频知识列表", BidToolLevel.T1,
                "列出当前租户可见的视频资产（标题、分类、标签、时长、解析状态与最近作业进度），只读。",
                List.of(
                        BidToolParam.string("query", false, "按标题/文件名/标签关键字过滤"),
                        BidToolParam.enumOf("category", false,
                                "业务分类：meeting 会议、training 培训、presentation 宣讲、other 其他",
                                List.of("meeting", "training", "presentation", "other")),
                        BidToolParam.enumOf("status", false, "解析状态过滤",
                                List.of("UPLOADING", "QUEUED", "PROCESSING", "READY", "FAILED")),
                        BidToolParam.integer("limit", false, "返回数量 1..100，默认 20")));
    }

    @Override
    public BidToolSpec spec() {
        return spec;
    }

    @Override
    public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
        String query = params.get("query") instanceof String s ? s : null;
        String category = params.get("category") instanceof String s ? s : null;
        String status = params.get("status") instanceof String s ? s : null;
        Integer limit = asInt(params, "limit");
        if (limit != null && (limit < 1 || limit > 100)) {
            throw BidToolException.badParam("inloe_video_list.limit 取值范围 1..100");
        }
        try {
            return service.listForTool(service.viewerFor(context), query, category, status,
                    limit == null ? 20 : limit);
        } catch (RuntimeException e) {
            throw VideoToolErrors.map(e);
        }
    }

    private static Integer asInt(Map<String, Object> params, String key) {
        Object value = params.get(key);
        return value instanceof Number n ? n.intValue() : null;
    }
}
