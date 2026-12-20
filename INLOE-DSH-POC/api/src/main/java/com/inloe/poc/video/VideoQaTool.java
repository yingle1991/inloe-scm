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

/** 视频知识问答（T1）：本地多模态检索 + 千帆知识库融合，回答带视频时间点引用，只读。 */
@Component
public class VideoQaTool implements BidTool {

    private final VideoService service;
    private final BidToolSpec spec;

    public VideoQaTool(VideoService service) {
        this.service = service;
        this.spec = new BidToolSpec("inloe_video_qa", "视频知识问答", BidToolLevel.T1,
                "针对某个视频提问，结合视频知识切片、带时间戳转写、关键帧 OCR/画面理解与千帆知识库 RAG 作答，"
                        + "返回回答、引用证据与视频时间点（startMs/startTime）。只读。",
                List.of(
                        BidToolParam.string("query", true, "问题，最长 1024 字符"),
                        BidToolParam.string("assetId", true, "目标视频资产 ID"),
                        BidToolParam.integer("topK", false, "本地证据条数 1..12，默认 6"),
                        BidToolParam.bool("useQianfan", false,
                                "是否融合千帆知识库检索，默认 true；未配置或失败时自动降级并标注 qianfan.status")));
    }

    @Override
    public BidToolSpec spec() {
        return spec;
    }

    @Override
    public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
        String query = params.get("query") instanceof String s ? s : null;
        if (query == null || query.isBlank()) {
            throw BidToolException.badParam("inloe_video_qa.query 不能为空");
        }
        String assetId = params.get("assetId") instanceof String s ? s.trim() : null;
        if (assetId == null || assetId.isEmpty()) {
            throw BidToolException.badParam("inloe_video_qa.assetId 不能为空");
        }
        Integer topK = params.get("topK") instanceof Number n ? n.intValue() : null;
        if (topK != null && (topK < 1 || topK > 12)) {
            throw BidToolException.badParam("inloe_video_qa.topK 取值范围 1..12");
        }
        Boolean useQianfan = params.get("useQianfan") instanceof Boolean b ? b : null;
        try {
            return service.qa(service.viewerFor(context), assetId,
                    new VideoDtos.QaRequest(query, topK, useQianfan, null));
        } catch (RuntimeException e) {
            throw VideoToolErrors.map(e);
        }
    }
}
