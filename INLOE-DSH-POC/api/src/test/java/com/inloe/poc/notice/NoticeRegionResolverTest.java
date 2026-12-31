package com.inloe.poc.notice;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class NoticeRegionResolverTest {

    @Test
    void siteDirectoryRegionTakesPrecedence() {
        assertEquals("北京市", NoticeRegionResolver.resolve("北京市", "https://fgw.beijing.gov.cn/a.html"));
        assertEquals("国家", NoticeRegionResolver.resolve(" 全国 ", "https://www.ndrc.gov.cn/a.html"));
        assertEquals("国家", NoticeRegionResolver.resolve("国家", "https://www.ndrc.gov.cn/a.html"));
        assertEquals("国家", NoticeRegionResolver.normalizeRegion(" 全国 "));
    }

    @Test
    void fallsBackToUrlDirectoryAndHostToken() {
        assertEquals("北京市", NoticeRegionResolver.resolve("", "https://fgw.beijing.gov.cn/fgwzwgk/2024zcwj/"));
        assertEquals("江苏省", NoticeRegionResolver.resolve(null, "https://gxt.jiangsu.gov.cn/col/col6281/index.html"));
        assertEquals("广州市", NoticeRegionResolver.resolve("", "https://gxj.gz.gov.cn/yw/tzgg/index.html"));
        assertEquals("西安市", NoticeRegionResolver.resolve("", "https://xadrc.xa.gov.cn/xwzx/tzgg/1.html"));
        assertEquals("深圳市", NoticeRegionResolver.resolve("", "https://www.sz.gov.cn/cn/xxgk/zfxxgj/tzgg/"));
        assertEquals("广东省", NoticeRegionResolver.resolve("", "https://gdstc.gd.gov.cn/zwgk_n/tzgg/index.html"));
    }

    @Test
    void unknownWhenNoRegionHint() {
        assertEquals("未知", NoticeRegionResolver.resolve("", "https://example.com/news/1.html"));
        assertEquals("未知", NoticeRegionResolver.resolve(null, null));
    }
}
