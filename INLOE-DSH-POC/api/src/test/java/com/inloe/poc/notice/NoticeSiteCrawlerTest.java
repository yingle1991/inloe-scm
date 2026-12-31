package com.inloe.poc.notice;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class NoticeSiteCrawlerTest {

    private final NoticeSiteCrawler crawler = new NoticeSiteCrawler(
            new NoticeSiteProperties(0, 10, 1, 2, 10, false, "", "", 25, "", ""));

    @Test
    void extractsArticlesFromStandardGovListPage() {
        String html = """
                <html><body>
                <div class="nav"><a href="./">首页</a><a href="./index.html">通知公告</a><a href="./index_2.html">下一页</a></div>
                <ul class="list">
                  <li><a href="./202612/t20261223_1410811.html" title="关于深入贯彻民营经济促进法实施法治护航行动的通知">关于深入贯彻民营经济促进法实施法治护航行动的通知</a><span class="date">2026-12-23</span></li>
                  <li><a href="./202612/t20261221_1410752.html">关于印发《关于完善民营企业参与国家重大项目建设长效机制的实施方案》的通知</a><em>2026-12-21</em></li>
                  <li><a href="/search/wjfb.html?websiteid=1&page=2">搜索结果翻页</a><span>2026-12-20</span></li>
                  <li><a href="https://mp.weixin.qq.com/s/abc123">关于征集2026年度科技项目的通知（外链）</a><span>2026-12-19</span></li>
                </ul>
                </body></html>
                """;
        List<NoticeSiteCrawler.ListItem> items = crawler.parseList(html,
                "https://www.ndrc.gov.cn/xwdt/tzgg/", 10);

        assertThat(items).hasSize(3);
        NoticeSiteCrawler.ListItem first = items.get(0);
        assertThat(first.title()).isEqualTo("关于深入贯彻民营经济促进法实施法治护航行动的通知");
        assertThat(first.url()).isEqualTo("https://www.ndrc.gov.cn/xwdt/tzgg/202612/t20261223_1410811.html");
        assertThat(first.date()).isEqualTo(LocalDate.of(2026, 12, 23));
        assertThat(items.get(1).date()).isEqualTo(LocalDate.of(2026, 12, 21));
        assertThat(items.get(2).url()).startsWith("https://mp.weixin.qq.com/");
    }

    @Test
    void extractsArticlesWhenDateInsideAnchorTextAndNestedMarkup() {
        String html = """
                <ul id="list">
                  <li>
                    <a target="_blank" href="/drc/c111433/202612/c00_32006598.shtml"
                       title="黑龙江省发展和改革委员会关于提前下达2027年中央财政常态化帮扶资金以工代赈任务计划的通知">
                      <p>黑龙江省发展和改革委员会关于提前下达2027年中央财政常态化帮扶资金以工代赈任务计划的通知</p>
                      <span class="date">2026-12-21</span>
                      <div class="clear"></div>
                    </a>
                  </li>
                  <li>
                    <a href="https://fgw.sz.gov.cn/zwgk/qt/tzgg/content/post_13128881.html">《深港跨境无人机物流运输项目谋划预研》中标公告 2026-12-25</a>
                  </li>
                </ul>
                """;
        List<NoticeSiteCrawler.ListItem> items = crawler.parseList(html,
                "https://drc.hlj.gov.cn/drc/c111433/common_list.shtml", 10);

        assertThat(items).hasSize(2);
        assertThat(items.get(0).title()).endsWith("以工代赈任务计划的通知").doesNotContain("2026-12-21");
        assertThat(items.get(0).url()).isEqualTo("https://drc.hlj.gov.cn/drc/c111433/202612/c00_32006598.shtml");
        assertThat(items.get(0).date()).isEqualTo(LocalDate.of(2026, 12, 21));
        assertThat(items.get(1).title()).isEqualTo("《深港跨境无人机物流运输项目谋划预研》中标公告");
        assertThat(items.get(1).url())
                .isEqualTo("https://fgw.sz.gov.cn/zwgk/qt/tzgg/content/post_13128881.html");
        assertThat(items.get(1).date()).isEqualTo(LocalDate.of(2026, 12, 25));
    }

    @Test
    void respectsMaxItemsAndDeduplicatesUrls() {
        String html = """
                <ul>
                  <li><a href="/202612/t20261223_1.html">关于第一个通知事项的公告内容说明</a><span>2026-12-23</span></li>
                  <li><a href="/202612/t20261223_1.html">关于第一个通知事项的公告内容说明</a><span>2026-12-23</span></li>
                  <li><a href="/202612/t20261222_2.html">关于第二个通知事项的公告内容说明</a><span>2026-12-22</span></li>
                  <li><a href="/202612/t20261221_3.html">关于第三个通知事项的公告内容说明</a><span>2026-12-21</span></li>
                </ul>
                """;
        List<NoticeSiteCrawler.ListItem> items = crawler.parseList(html, "https://example.gov.cn/tzgg/", 2);
        assertThat(items).hasSize(2);
        assertThat(items).extracting(NoticeSiteCrawler.ListItem::url).doesNotHaveDuplicates();
    }

    @Test
    void skipsIndexPagesNavigationAndPaginationLinks() {
        String html = """
                <html><body>
                <div class="nav">
                  <a href="/tzgg/index.html">通知公告列表首页</a>
                  <a href="/tzgg/index_2.html">下一页列表</a>
                  <a href="/xxgk/zcjd.html">政策解读专栏入口</a>
                </div>
                <ul>
                  <li><a href="/tzgg/202612/t20261220_12345.html">关于开展2026年度项目申报工作的通知</a><span>2026-12-20</span></li>
                </ul>
                </body></html>
                """;
        List<NoticeSiteCrawler.ListItem> items = crawler.parseList(html, "https://example.gov.cn/tzgg/", 10);
        assertThat(items).hasSize(1);
        assertThat(items.get(0).url()).endsWith("t20261220_12345.html");
    }

    @Test
    void parsesDetailTitleDateSourceAndContentFromTrsEditor() {
        String html = """
                <html><head>
                  <title>关于组织申报2026年度专项资金项目的通知_北京市发展和改革委员会</title>
                  <meta name="ArticleTitle" content="关于组织申报2026年度专项资金项目的通知">
                  <meta name="PubDate" content="2026-12-24 09:30:00">
                  <meta name="ContentSource" content="北京市发展和改革委员会">
                  <style>.trs_editor{color:#333}</style>
                </head><body>
                  <div class="header">北京市发展和改革委员会</div>
                  <div class="article">
                    <h1>关于组织申报2026年度专项资金项目的通知</h1>
                    <div class="info">发布时间：2026-12-24 09:30 来源：北京市发展和改革委员会</div>
                    <div class="TRS_Editor">
                      <p>各有关单位：</p>
                      <p>根据《专项资金管理办法》，现组织开展2026年度专项资金项目申报工作。</p>
                      <div>一、申报条件<br/>项目须符合国家产业政策。</div>
                      <div>【打印本页】</div>
                    </div>
                  </div>
                  <script>var hidden = '不应出现的脚本内容';</script>
                  <div class="footer">版权所有 北京市发展和改革委员会</div>
                </body></html>
                """;
        NoticeSiteCrawler.Detail detail = crawler.parseDetail(html, "备用标题");

        assertThat(detail.title()).isEqualTo("关于组织申报2026年度专项资金项目的通知");
        assertThat(detail.publishDate()).isEqualTo(LocalDate.of(2026, 12, 24));
        assertThat(detail.source()).isEqualTo("北京市发展和改革委员会");
        assertThat(detail.content())
                .contains("各有关单位：")
                .contains("现组织开展2026年度专项资金项目申报工作。")
                .contains("一、申报条件\n项目须符合国家产业政策。")
                .doesNotContain("var hidden")
                .doesNotContain("不应出现的脚本内容")
                .doesNotContain("【打印本页】");
    }

    @Test
    void parsesDetailWithLabelledDateAndParagraphFallback() {
        String html = """
                <html><body>
                <div class="main">
                  <h2 class="article-title">关于印发《2027年重点建设项目清单》的通知</h2>
                  <div class="meta">成文日期：2026年12月18日 来源：某省发展和改革委员会</div>
                  <div class="article-content">
                    <p>各市（州）人民政府，省直有关部门：</p>
                    <p>为加快推进重点项目建设，现将《2027年重点建设项目清单》印发给你们，请结合实际认真组织实施。</p>
                  </div>
                </div>
                </body></html>
                """;
        NoticeSiteCrawler.Detail detail = crawler.parseDetail(html, "备用标题");
        assertThat(detail.title()).isEqualTo("关于印发《2027年重点建设项目清单》的通知");
        assertThat(detail.publishDate()).isEqualTo(LocalDate.of(2026, 12, 18));
        assertThat(detail.source()).isEqualTo("某省发展和改革委员会");
        assertThat(detail.content()).contains("各市（州）人民政府").contains("认真组织实施");
    }

    @Test
    void resolvesUrlsAndDetectsExternalHosts() {
        assertThat(NoticeSiteCrawler.resolveUrl("https://www.ndrc.gov.cn/xwdt/tzgg/",
                "./202612/t20261223_1410811.html"))
                .isEqualTo("https://www.ndrc.gov.cn/xwdt/tzgg/202612/t20261223_1410811.html");
        assertThat(NoticeSiteCrawler.resolveUrl("https://www.ndrc.gov.cn/xwdt/tzgg/",
                "//fgw.beijing.gov.cn/a.html")).isEqualTo("https://fgw.beijing.gov.cn/a.html");
        assertThat(NoticeSiteCrawler.isExternal("https://www.ndrc.gov.cn/xwdt/tzgg/",
                "https://ndrc.gov.cn/xwdt/tzgg/202612/t20261223_1.html")).isFalse();
        assertThat(NoticeSiteCrawler.isExternal("https://www.ndrc.gov.cn/xwdt/tzgg/",
                "https://mp.weixin.qq.com/s/abc")).isTrue();
    }

    @Test
    void detectsAttachmentUrls() {
        assertThat(NoticeSiteCrawler.isAttachmentUrl(
                "https://fgw.tj.gov.cn/zwgk/szfxxgk/tzgg/W020261217331275556310.doc")).isTrue();
        assertThat(NoticeSiteCrawler.isAttachmentUrl(
                "https://example.gov.cn/files/%E9%80%9A%E7%9F%A5.PDF?download=1")).isTrue();
        assertThat(NoticeSiteCrawler.isAttachmentUrl("https://example.gov.cn/file.xlsx#sheet1")).isTrue();
        assertThat(NoticeSiteCrawler.isAttachmentUrl(
                "https://www.ndrc.gov.cn/xwdt/tzgg/202612/t20261223_1410811.html")).isFalse();
        assertThat(NoticeSiteCrawler.isAttachmentUrl("https://example.gov.cn/notice/12345")).isFalse();
        assertThat(NoticeSiteCrawler.isAttachmentUrl("")).isFalse();
        assertThat(NoticeSiteCrawler.isAttachmentUrl(null)).isFalse();
    }

    @Test
    void ignoresNoiseSourceAndReturnsEmptySource() {
        String html = """
                <html><head>
                  <title>关于2026年度项目申报的通知_北京市科学技术委员会</title>
                </head><body>
                  <h1>关于2026年度项目申报的通知</h1>
                  <div class="info">发布时间：2026-12-24 10:00 <span>来源：</span><span class="share">分享：</span></div>
                  <div class="article-content">
                    <p>各有关单位：现组织开展2026年度项目申报工作，请按要求报送材料。</p>
                  </div>
                </body></html>
                """;
        NoticeSiteCrawler.Detail detail = crawler.parseDetail(html, "备用标题");
        assertThat(detail.source()).isEmpty();
        assertThat(detail.publishDate()).isEqualTo(LocalDate.of(2026, 12, 24));
        assertThat(detail.content()).contains("现组织开展2026年度项目申报工作");
    }

    @Test
    void parsesDateAndSourceAfterLongTagRunWithoutStackOverflow() {
        String longTags = "<span></span>".repeat(3000);
        String html = "<html><body>"
                + "<h1>关于长标签串的通知</h1>"
                + "<div class=\"info\">发布时间：" + longTags + "2026-12-25 09:30</div>"
                + "<div class=\"info\">来源：" + longTags + "某省科学技术厅</div>"
                + "<div class=\"article-content\"><p>各有关单位：现组织开展项目申报工作。</p></div>"
                + "</body></html>";
        NoticeSiteCrawler.Detail detail = crawler.parseDetail(html, "备用标题");
        assertThat(detail.publishDate()).isEqualTo(LocalDate.of(2026, 12, 25));
        assertThat(detail.source()).isEqualTo("某省科学技术厅");
        assertThat(detail.content()).contains("现组织开展项目申报工作");
    }

    @Test
    void parsesHunanGovernmentListVariants() {
        String fgw = """
                <ul class="hy-list-box">
                  <li><a href="/fgw/xxgk_70899/tzgg/202612/t20261225_34135405.html" target="_blank">2026-12-25关于调整我省招标投标信用评价结果应用有关事项的通知</a></li>
                  <li><a href="/fgw/xxgk_70899/tzgg/202612/t20261223_34133951.html" target="_blank">2026-12-23关于申报2027年中央预算内水利投资建议计划的公示</a></li>
                </ul>
                """;
        List<NoticeSiteCrawler.ListItem> fgwItems = crawler.parseList(fgw,
                "https://fgw.hunan.gov.cn/fgw/xxgk_70899/tzgg/newxxgklist_nochn.html", 10);
        assertThat(fgwItems).hasSize(2);
        assertThat(fgwItems.get(0).title()).isEqualTo("关于调整我省招标投标信用评价结果应用有关事项的通知");
        assertThat(fgwItems.get(0).date()).isEqualTo(LocalDate.of(2026, 12, 25));
        assertThat(fgwItems.get(0).url()).isEqualTo(
                "https://fgw.hunan.gov.cn/fgw/xxgk_70899/tzgg/202612/t20261225_34135405.html");

        String kjt = """
                <ul class="list_gkzd_content">
                  <li><a href="/kjt/xxgk/tzgg/tzgg_1/202612/t20261228_34135825.html" target="_blank" title="关于开展2026年度科技型企业孵化器统计调查工作的通知">
                    关于开展2026年度科技型企业孵化器统计调查工作的通知
                  </a><span>2026-12-28</span></li>
                  <li><a href="/kjt/xxgk/tzgg/tzgg_1/202612/t20261227_34135681.html" target="_blank" title="湖南省科学技术厅关于2026年湖南省科技政策宣贯短视频作品创作大赛报名的通知">
                    湖南省科学技术厅关于2026年湖南省科技政策宣贯短视频作品创作大赛报名的通知
                  </a><span>2026-12-27</span></li>
                </ul>
                """;
        List<NoticeSiteCrawler.ListItem> kjtItems = crawler.parseList(kjt,
                "https://kjt.hunan.gov.cn/kjt/xxgk/tzgg/tzgg_1/index.html", 10);
        assertThat(kjtItems).hasSize(2);
        assertThat(kjtItems.get(0).date()).isEqualTo(LocalDate.of(2026, 12, 28));
        assertThat(kjtItems.get(0).url()).isEqualTo(
                "https://kjt.hunan.gov.cn/kjt/xxgk/tzgg/tzgg_1/202612/t20261228_34135825.html");

        String gxt = """
                <table class="table"><tbody id="list">
                  <tr><td align="center"> 430S00/2026-072788</td><td><a href="/gxt/xxgk_71033/tzgg/202612/t20261225_34135414.html" title="关于组织推荐第二批国家中小企业公共服务示范平台（基地）创建对象及开展第一批创建对象中期评测工作的通知" target="_blank">关于组织推荐第二批国家中小企业公共服务示范平台（基...</a></td><td align="center">2026-12-25</td></tr>
                  <tr><td align="center"> 430S00/2026-072660</td><td><a href="/gxt/xxgk_71033/tzgg/202612/t20261225_34134993.html" title="关于公布湖南省重点工业行业能效头雁企业名单（2026年度）的通知" target="_blank">关于公布湖南省重点工业行业能效头雁企业名单（202...</a></td><td align="center">2026-12-25</td></tr>
                </tbody></table>
                """;
        List<NoticeSiteCrawler.ListItem> gxtItems = crawler.parseList(gxt,
                "https://gxt.hunan.gov.cn/gxt/xxgk_71033/tzgg/index.html", 10);
        assertThat(gxtItems).hasSize(2);
        assertThat(gxtItems.get(0).title()).isEqualTo(
                "关于组织推荐第二批国家中小企业公共服务示范平台（基地）创建对象及开展第一批创建对象中期评测工作的通知");
        assertThat(gxtItems.get(0).date()).isEqualTo(LocalDate.of(2026, 12, 25));
        assertThat(gxtItems.get(0).url()).isEqualTo(
                "https://gxt.hunan.gov.cn/gxt/xxgk_71033/tzgg/202612/t20261225_34135414.html");
    }

    @Test
    void acceptsNumericArticleDirectoryIndexAndHanwebArticleUrls() {
        String html = """
                <ul class="nav">
                  <li><a href="/col/col1599544/index.html">通知公告栏目入口</a></li>
                  <li><a href="/tzgg/index_2.html">下一页列表入口</a></li>
                </ul>
                <ul class="list">
                  <li><a href="/hbgyhxxht/xwzx32/tzgg83/2026122514032965413/index.html">关于公布2026年度河北省工业企业研发机构名单的通知</a><span>2026-12-25</span></li>
                  <li><a href="/col/col1229892974/art/2026/art_69d1a1e5c7d5417ca0e18180aef00fc8.html" title="关于2026年浙江省工业智能体平台遴选结果的公示">关于2026年浙江省工业智能体平台遴选结果的公示</a><span>2026-12-25</span></li>
                </ul>
                """;
        List<NoticeSiteCrawler.ListItem> items = crawler.parseList(html,
                "https://example.gov.cn/tzgg/index.html", 10);
        assertThat(items).hasSize(2);
        assertThat(items.get(0).url())
                .isEqualTo("https://example.gov.cn/hbgyhxxht/xwzx32/tzgg83/2026122514032965413/index.html");
        assertThat(items.get(1).url())
                .isEqualTo("https://example.gov.cn/col/col1229892974/art/2026/art_69d1a1e5c7d5417ca0e18180aef00fc8.html");
        assertThat(items.get(1).date()).isEqualTo(LocalDate.of(2026, 12, 25));
    }

    @Test
    void buildsHanwebDynamicListUrlFromUnitBuildScript() {
        String html = """
                <script id="5ef125fbee2a47089fbf2699ec8c8445"
                  src="/cms_files/default/script/AuthorizedRead/unitbuild.js?v=4.5.12.1-ZJSJYH-U59"
                  webId="3185" parseType="bulidstatic"
                  url="/api-gateway/jpaas-publish-server/front/page/build/unit"
                  queryData="{'parseType':'bulidstatic','webId':'3185','tplSetId':'o0YcVHHq5vWtr3uiCp4SY','pageType':'column','tagId':'信息列表','editType':'null','pageId':'1599544'}"></script>
                """;
        List<String> urls = NoticeSiteCrawler.dynamicListUrls(html,
                "https://fzggw.zj.gov.cn/col/col1599544/index.html");
        assertThat(urls).hasSize(1);
        assertThat(urls.get(0)).startsWith(
                "https://fzggw.zj.gov.cn/api-gateway/jpaas-publish-server/front/page/build/unit?");
        assertThat(urls.get(0)).contains("webId=3185").contains("pageId=1599544");
    }

    @Test
    void parsesEmbeddedArticleListFromScript() {
        String html = """
                <script>
                var listData = {
                  articleList: [{"classify":0,"title":"2026年江西省高成长性科技型企业公示","pubDate":"2026-12-25 12:24","urls":"{\\"pc\\":\\"/jxskxjst/col/col27029/content/content_2136317323136696320.html\\"}","contentSource":"江西省科学技术厅"},{"classify":0,"title":"2026年第二批江西省技术创新中心拟组建名单公示","pubDate":"2026-12-24 17:34","urls":"{\\"pc\\":\\"/jxskxjst/col/col27029/content/content_2136035195006189568.html\\"}"}],
                  total: 2
                };
                </script>
                """;
        List<NoticeSiteCrawler.ListItem> items = crawler.parseEmbeddedList(html,
                "https://kjt.jiangxi.gov.cn/jxskxjst/col/col27029/index.html", 10);
        assertThat(items).hasSize(2);
        assertThat(items.get(0).title()).isEqualTo("2026年江西省高成长性科技型企业公示");
        assertThat(items.get(0).url()).isEqualTo(
                "https://kjt.jiangxi.gov.cn/jxskxjst/col/col27029/content/content_2136317323136696320.html");
        assertThat(items.get(0).date()).isEqualTo(LocalDate.of(2026, 12, 25));
        assertThat(items.get(1).date()).isEqualTo(LocalDate.of(2026, 12, 24));
    }

    @Test
    void resolvesDeferredListUrlFromCidAnchor() {
        String html = """
                <div id="iframe"></div>
                <a href="#" data-url='./fdzdgknr/zcwj_public/' title='政策文件' class="muluShow bezeroHide" cid='17076'>政策文件</a>
                <a href="#" data-url='./fdzdgknr/gfxwj2/' title='规范性文件' cid='17077'>规范性文件</a>
                <script>$("#iframe").load(url);</script>
                """;
        assertThat(crawler.resolveDeferredListUrl(html,
                "https://gxt.nmg.gov.cn/zwgk/index.html?gk=2&cid=17076"))
                .isEqualTo("https://gxt.nmg.gov.cn/zwgk/fdzdgknr/zcwj_public/");
        assertThat(crawler.resolveDeferredListUrl(html,
                "https://gxt.nmg.gov.cn/zwgk/index.html?gk=2&cid=99999")).isNull();
        assertThat(crawler.resolveDeferredListUrl(html,
                "https://gxt.nmg.gov.cn/zwgk/index.html?gk=2")).isNull();
    }

    @Test
    void parsesDatesFromUrlsAndText() {
        assertThat(NoticeSiteCrawler.dateFromUrl("https://www.ndrc.gov.cn/xwdt/tzgg/202612/t20261223_1410811.html"))
                .isEqualTo(LocalDate.of(2026, 12, 23));
        assertThat(NoticeSiteCrawler.dateFromUrl("https://example.gov.cn/art/2026/12/24/art_1234.html"))
                .isEqualTo(LocalDate.of(2026, 12, 24));
        assertThat(NoticeSiteCrawler.dateFromUrl("https://example.gov.cn/2026-12-24/notice.html"))
                .isEqualTo(LocalDate.of(2026, 12, 24));
        assertThat(NoticeSiteCrawler.extractDate("发布时间：2026年12月24日")).isEqualTo(LocalDate.of(2026, 12, 24));
        assertThat(NoticeSiteCrawler.extractDate("2026/2/30 无效日期")).isNull();
    }

    @Test
    void prefersRealOnclickLinksOverAttachmentLinks() {
        String html = """
                <ul class="list-main-group">
                  <li class="item">
                    <a onclick="isDownLoad(this,'https://fzgg.tj.gov.cn/xxfb/tzggx/202612/t20261224_7694973.html')"
                       title="天津市发展改革委关于调整我市成品油价格的公告" target="_blank">
                      <span class="list-main-title">天津市发展改革委关于调整我市成品油价格的公告</span>
                      <span class="list-main-date">2026-12-24</span>
                    </a>
                    <div class="hidDom">
                      <a href="https://fzgg.tj.gov.cn/xxfb/tzggx/202612/W020261224769497300001.doc">天津市成品油价格调整公告附件下载文件</a>
                    </div>
                  </li>
                  <li class="item">
                    <a onclick="isDownLoad(this,'/xxfb/tzggx/202612/t20261223_7694134.html')"
                       title="关于向社会公开征求收费管理办法意见的公告" target="_blank">
                      <span class="list-main-title">关于向社会公开征求收费管理办法意见的公告</span>
                      <span class="list-main-date">2026-12-23</span>
                    </a>
                    <div class="hidDom">
                      <a href="/xxfb/tzggx/202612/W020261223769413400001.pdf">收费管理办法征求意见稿附件下载</a>
                    </div>
                  </li>
                </ul>
                """;
        List<NoticeSiteCrawler.ListItem> items = crawler.parseList(html,
                "https://fzgg.tj.gov.cn/xxfb/tzggx/", 10);
        assertThat(items).hasSize(2);
        assertThat(items.get(0).url()).isEqualTo("https://fzgg.tj.gov.cn/xxfb/tzggx/202612/t20261224_7694973.html");
        assertThat(items.get(0).title()).isEqualTo("天津市发展改革委关于调整我市成品油价格的公告");
        assertThat(items.get(0).date()).isEqualTo(LocalDate.of(2026, 12, 24));
        assertThat(items.get(1).url()).endsWith("/xxfb/tzggx/202612/t20261223_7694134.html");
        assertThat(items).noneMatch(i -> NoticeSiteCrawler.isAttachmentUrl(i.url()));
    }

    @Test
    void extractsOnclickTableRowsWithDateCell() {
        String html = """
                <table class="cy_tools_table">
                  <tr>
                    <td class="no">1</td>
                    <td class="title"><div onclick="window.parent.openW('/kjjh_tztg_all/20261225/5983.html')"
                        title="关于发布国家重点研发计划量智融合关键技术研究重点专项2026年度项目申报指南的通知">关于发布...2026年度项目申报指南的通知</div></td>
                    <td class="unit">北京市科学技术委员会</td>
                    <td class="date">2026-12-25</td>
                  </tr>
                  <tr>
                    <td class="no">2</td>
                    <td class="title"><div onclick="window.parent.openW('/kjjh_tztg_all/20261224/5982.html')"
                        title="江苏省科学技术厅关于发布创新生物药重点专项2026年度项目申报指南的通知">江苏省...</div></td>
                    <td class="unit">江苏省科学技术厅</td>
                    <td class="date">2026-12-24</td>
                  </tr>
                </table>
                """;
        List<NoticeSiteCrawler.ListItem> items = crawler.parseList(html,
                "https://service.most.gov.cn/kjjh_tztg/", 10);
        assertThat(items).hasSize(2);
        assertThat(items.get(0).url()).isEqualTo("https://service.most.gov.cn/kjjh_tztg_all/20261225/5983.html");
        assertThat(items.get(0).title()).contains("量智融合关键技术研究");
        assertThat(items.get(0).date()).isEqualTo(LocalDate.of(2026, 12, 25));
        assertThat(items.get(1).date()).isEqualTo(LocalDate.of(2026, 12, 24));
    }

    @Test
    void filtersHiddenNavDuplicatesAndSortsNewestItemsFirst() {
        String html = """
                <header>
                  <div class="nav"><a href="/tzgg/t20261225_1.html">关于开展科技型企业孵化器统计调查工作的通知</a><span>2026-12-25</span></div>
                </header>
                <div style="display:none">
                  <a href="/tzgg/t20261224_2.html">关于省科技创新计划项目拟终止项目的公示</a><span>2026-12-24</span>
                </div>
                <ul class="list">
                  <li><a href="/tzgg/t20230306_9.html">关于推荐自然科学研究系列高级职称评审专家入库的通知</a><span>2026-03-06</span></li>
                  <li><a href="/tzgg/t20261225_1.html">关于开展科技型企业孵化器统计调查工作的通知</a><span>2026-12-25</span></li>
                  <li><a href="/tzgg/t20261224_2.html">关于省科技创新计划项目拟终止项目的公示</a><span>2026-12-24</span></li>
                  <li><a href="/tzgg/t20261223_3.html">关于省自科基金项目变更的公示第八批</a><span>2026-12-23</span></li>
                </ul>
                """;
        List<NoticeSiteCrawler.ListItem> items = crawler.parseList(html,
                "https://kjt.hunan.gov.cn/kjt/xxgk/tzgg/tzgg_1/index.html", 2);
        assertThat(items).hasSize(2);
        assertThat(items.get(0).url()).endsWith("t20261225_1.html");
        assertThat(items.get(1).url()).endsWith("t20261224_2.html");
        List<NoticeSiteCrawler.ListItem> all = crawler.parseList(html,
                "https://kjt.hunan.gov.cn/kjt/xxgk/tzgg/tzgg_1/index.html", 10);
        assertThat(all).hasSize(4);
        assertThat(all.get(3).url()).endsWith("t20230306_9.html");
    }

    @Test
    void recognizesAttachmentViewerQueryUrls() {
        assertThat(NoticeSiteCrawler.isAttachmentUrl(
                "https://fgw.ln.gov.cn/pdfjs/web/viewer.html?file=/files/202612/t20261224.pdf")).isTrue();
        assertThat(NoticeSiteCrawler.isAttachmentUrl(
                "https://example.gov.cn/viewer.html?file=%2Ffiles%2Fnotice.PDF&download=1")).isTrue();
    }

    @Test
    void ignoresScriptTemplateAsSource() {
        String html = """
                <html><head>
                  <meta name="ContentSource" content="'+docSource+'">
                </head><body>
                  <h1>关于2026年度项目申报的通知</h1>
                  <div>发布时间：2026-12-24</div>
                  <div class="article-content"><p>现组织开展2026年度项目申报工作，请按要求报送材料。</p></div>
                </body></html>
                """;
        NoticeSiteCrawler.Detail detail = crawler.parseDetail(html, "备用标题");
        assertThat(detail.source()).isEmpty();
        assertThat(detail.content()).contains("现组织开展2026年度项目申报工作");
    }

    @Test
    void prefersShortTitleAttributeWhenAnchorWrapsSummaryCard() {
        String html = """
                <ul class="j-list-ul">
                  <li>
                    <a href="/gg/20261222/abc.html" title="2026年第二批产业结构调整专项补助资金支持项目公示">
                      <div><h2>2026年第二批产业结构调整专项补助资金支持项目公示</h2>
                      <p>根据《上海市产业结构调整专项补助办法》，我委组织开展了专项资金申报和评审工作，现将拟支持项目予以公示。</p>
                      <span>2026-12-22</span></div>
                    </a>
                  </li>
                </ul>
                """;
        List<NoticeSiteCrawler.ListItem> items = crawler.parseList(html,
                "https://www.sheitc.sh.gov.cn/gg/index.html", 10);
        assertThat(items).hasSize(1);
        assertThat(items.get(0).title()).isEqualTo("2026年第二批产业结构调整专项补助资金支持项目公示");
    }

    @Test
    void discoversJsonAjaxAndArticleJsonEndpoints() {
        String jiangxi = """
                <script>var channel = {"urls":"{\\"pc\\":\\"/jxsgyhxxht/gztz/index.html\\"}",
                  "articleJson":"/jxsgyhxxht/gztz/gztz-articleList.json"};</script>
                """;
        List<String> urls = NoticeSiteCrawler.dynamicListUrls(jiangxi,
                "https://gxt.jiangxi.gov.cn/jxsgyhxxht/gztz/index.html");
        assertThat(urls).contains("https://gxt.jiangxi.gov.cn/jxsgyhxxht/gztz/gztz-articleList.json");

        String hubei = """
                <script>function initData(){ $.ajax({type:'GET', url:'/fbjd/zc/zcwj/qtgk.json', dataType:'json'}); }</script>
                """;
        List<String> hubeiUrls = NoticeSiteCrawler.dynamicListUrls(hubei,
                "https://fgw.hubei.gov.cn/fbjd/zc/zcwj/");
        assertThat(hubeiUrls).contains("https://fgw.hubei.gov.cn/fbjd/zc/zcwj/qtgk.json");
    }

    @Test
    void parsesHanwebRecordsetCdataList() {
        String html = """
                <div id="10215"><script type="text/xml"><datastore>
                <recordset>
                <record><![CDATA[
                <li class="wip_col_listli"><a href="https://gxj.dl.gov.cn/art/2026/12/22/art_1666_2548516.html"
                  title="关于组织参加2026年国家级制造业单项冠军企业遴选认定和复核评价工作的通知">关于组织参加2026年国家级制造业单项冠军企业遴选认定和复核评价工作的通知</a>
                  <span>[2026-12-22]</span></li>]]></record>
                <record><![CDATA[
                <li class="wip_col_listli"><a href="https://gxj.dl.gov.cn/art/2026/12/17/art_1666_2547989.html"
                  title="关于2026年大连市工业设计中心拟认定名单的公示">关于2026年大连市工业设计中心拟认定名单的公示</a>
                  <span>[2026-12-17]</span></li>]]></record>
                </recordset>
                </datastore></script></div>
                """;
        List<NoticeSiteCrawler.ListItem> items = crawler.parseEmbeddedList(html,
                "https://gxj.dl.gov.cn/col/col1666/index.html", 10);
        assertThat(items).hasSize(2);
        assertThat(items.get(0).date().toString()).isEqualTo("2026-12-22");
        assertThat(items.get(0).title()).startsWith("关于组织参加2026年");
        assertThat(items.get(1).url()).endsWith("art_1666_2547989.html");
    }

    @Test
    void prefersListItemTitleWhenDetailTitleIsGenericColumnName() {
        String html = """
                <html><head>
                  <title>通知公告-政务公开-厦门市科学技术局</title>
                  <meta name="ColumnName" content="通知公告" />
                </head><body>
                  <div class="article_title">厦门市科学技术局关于转发国家重点研发计划项目申报指南的通知</div>
                  <div class="article_time">时间：2026-12-25 15:59</div>
                  <div class="article_content"><p>各有关单位：现转发项目申报指南，请按要求组织申报。</p></div>
                </body></html>
                """;
        NoticeSiteCrawler.Detail detail = crawler.parseDetail(html,
                "厦门市科学技术局关于转发国家重点研发计划项目申报指南的通知");
        assertThat(detail.title()).isEqualTo("厦门市科学技术局关于转发国家重点研发计划项目申报指南的通知");
    }

    @Test
    void ignoresHiddenClockWidgetDateWhenPublishingDateExists() {
        String html = """
                <html><head><meta name="PubDate" content="" /></head><body>
                  <span id="current-time" style="display:none;">2024年1月19日&nbsp;星期五</span>
                  <h1>关于调整我市生活垃圾中转服务收费标准的通知</h1>
                  <div class="time">2026-12-15</div>
                  <div class="article-content"><p>现就调整我市生活垃圾中转服务收费标准有关事项通知如下。</p></div>
                </body></html>
                """;
        NoticeSiteCrawler.Detail detail = crawler.parseDetail(html, "关于调整我市生活垃圾中转服务收费标准的通知");
        assertThat(detail.publishDate().toString()).isEqualTo("2026-12-15");
    }
}
