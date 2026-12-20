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

/** 视频资产详情（T1）：返回资产元数据、解析结论、转写、关键帧与知识切片，只读。 */
@Component
public class VideoGetTool implements BidTool {

    private final VideoService service;
    private final BidToolSpec spec;

    public VideoGetTool(VideoService service) {
        this.service = service;
        this.spec = new BidToolSpec("inloe_video_get", "视频资产详情", BidToolLevel.T1,
                "按 assetId 获取视频资产详情：会议/培训解析结论（摘要、章节、决议、行动项、知识点、测验）、"
                        + "带时间戳转写、关键帧 OCR/画面理解与混合知识切片。只读。",
                List.of(BidToolParam.string("assetId", true,
                        "视频资产 ID（可由 inloe_video_list 或 inloe_video_search 获得）")));
    }

    @Override
    public BidToolSpec spec() {
        return spec;
    }

    @Override
    public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
        String assetId = params.get("assetId") instanceof String s ? s.trim() : null;
        if (assetId == null || assetId.isEmpty()) {
            throw BidToolException.badParam("inloe_video_get.assetId 不能为空");
        }
        try {
            return service.describeForTool(service.viewerFor(context), assetId);
        } catch (RuntimeException e) {
            throw VideoToolErrors.map(e);
        }
    }
}
