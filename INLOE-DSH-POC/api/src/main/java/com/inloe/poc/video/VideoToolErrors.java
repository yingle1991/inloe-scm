package com.inloe.poc.video;

import com.inloe.poc.bid.tools.BidToolException;
import org.springframework.security.access.AccessDeniedException;

/** 把业务异常统一映射为工具契约异常，保持数字员工工具返回的 {error:{code,message}} 一致。 */
final class VideoToolErrors {

    private VideoToolErrors() {
    }

    static BidToolException map(RuntimeException e) {
        if (e instanceof BidToolException tool) {
            return tool;
        }
        if (e instanceof VideoException video) {
            return new BidToolException(video.status(), video.code(),
                    video.getMessage() == null ? video.code() : video.getMessage());
        }
        if (e instanceof AccessDeniedException denied) {
            return BidToolException.forbidden(denied.getMessage() == null ? "无权访问视频知识" : denied.getMessage());
        }
        return BidToolException.failed("视频知识工具执行失败：" + VideoModelClient.safeMessage(e));
    }
}
