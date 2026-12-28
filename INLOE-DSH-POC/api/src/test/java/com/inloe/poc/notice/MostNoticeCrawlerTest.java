package com.inloe.poc.notice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

class MostNoticeCrawlerTest {

    private final MostNoticeCrawler crawler = new MostNoticeCrawler(
            new MostNoticeProperties("https://service.most.gov.cn", 0, 20, 1, false));

    private static final String LIST_HTML = """
            <div class="page">共425条记录 1/43页</div>
            <table>
            <tr>
              <td class="table_gkgs_no">1</td>
              <td class="table_gkgs_title">
                <div onclick="window.parent.openW('/kjjh_tztg_all/20261224/5982.html')" title="江苏省科学技术厅关于发布国家重点研发计划“创新生物药”重点专项2026年度项目申报指南的通知">
            江苏省科学技术厅关于发布国家重点研发计划“创新生物药”重点专项2026年度项目申报...      </div>
              </td>
              <td class="table_gkgs_unit" title="江苏省科学技术厅"><div>江苏省科学技术厅</div></td>
              <td class="table_gkgs_date">2026-12-24</td>
            </tr>
            <tr>
              <td class="table_gkgs_no">2</td>
              <td class="table_gkgs_title">
                <div onclick="window.parent.openW('https://mp.weixin.qq.com/s/abc')" title="关于征集&amp;推荐2026年度科技项目的通知">
                </div>
              </td>
              <td class="table_gkgs_unit" title="科技部"><div>科技部</div></td>
              <td class="table_gkgs_date">2026-12-23</td>
            </tr>
            </table>
            """;

    private static final String DETAIL_HTML = """
            <html><head><style>.article__title{color:#000}</style></head><body>
            <div class="news_content_box">
            <div class="article-nav"><span>[放大]</span><span>[还原]</span><span>[缩小]</span><span>[打印]</span></div>
            <h1 class="article__title">关于发布“创新生物药”重点专项</br>2026年度项目申报指南的通知</h1>
            <p class="article__subTitle" style="padding: 20px 0; text-align: center;">
                发布时间：<span>2026年12月24日</span> 来源：<span>江苏省科学技术厅</span>
            </p>
            <div class="article-body section1">
                <p>各有关单位：</p>
                <div>根据《国家重点研发计划管理暂行办法》等有关要求，现将&ldquo;创新生物药&rdquo;重点专项<strong>2026年度</strong>项目申报指南予以发布。</div>
                <div>一、申报条件<br/>项目须整体申报。</div>
                <div>&#160; 联系单位：江苏省科学技术厅&nbsp;&nbsp;联系电话：025-12345678</div>
            </div>
            <script>var hidden = '不应出现的脚本内容';</script>
            <style>.browserItems{text-align:center}</style>
            <div id="jianrong" class="cy_popup_bg">浏览器兼容弹窗内容</div>
            <div class="layout_footer_bra">页脚内容</div>
            <div id="copyright">版权信息</div>
            </body></html>
            """;

    @Test
    void parsesListPageRowsAndTotalPages() {
        MostNoticeCrawler.ListPage page = crawler.parseList(LIST_HTML);

        assertThat(page.totalPages()).isEqualTo(43);
        assertThat(page.items()).hasSize(2);
        MostNoticeCrawler.ListItem first = page.items().get(0);
        assertThat(first.title()).startsWith("江苏省科学技术厅关于发布国家重点研发计划").endsWith("申报指南的通知");
        assertThat(first.path()).isEqualTo("/kjjh_tztg_all/20261224/5982.html");
        assertThat(first.unit()).isEqualTo("江苏省科学技术厅");
        assertThat(first.date()).isEqualTo("2026-12-24");
        MostNoticeCrawler.ListItem second = page.items().get(1);
        assertThat(second.title()).isEqualTo("关于征集&推荐2026年度科技项目的通知");
        assertThat(second.path()).isEqualTo("https://mp.weixin.qq.com/s/abc");
    }

    @Test
    void parsesDetailTitleDateSourceAndContent() {
        MostNoticeCrawler.Detail detail = crawler.parseDetail(DETAIL_HTML);

        assertThat(detail.title()).isEqualTo("关于发布“创新生物药”重点专项2026年度项目申报指南的通知");
        assertThat(detail.publishDate()).isEqualTo("2026年12月24日");
        assertThat(detail.source()).isEqualTo("江苏省科学技术厅");
        assertThat(detail.content())
                .contains("各有关单位：")
                .contains("现将“创新生物药”重点专项2026年度项目申报指南予以发布。")
                .contains("一、申报条件\n项目须整体申报。")
                .contains("联系单位：江苏省科学技术厅 联系电话：025-12345678")
                .doesNotContain("var hidden")
                .doesNotContain("不应出现的脚本内容")
                .doesNotContain("浏览器兼容弹窗内容")
                .doesNotContain("页脚内容")
                .doesNotContain("版权信息")
                .doesNotContain("color:#000")
                .doesNotContain("[放大]");
    }

    @Test
    void fallsBackToNewsContentBoxAndStripsToolbar() {
        String html = """
                <html><body>
                <div class="news_content_box">
                  <div class="article-nav"><span>[放大]</span><span>[打印]</span></div>
                  <p>附件：申报指南.docx</p>
                </div>
                </body></html>
                """;
        MostNoticeCrawler.Detail detail = crawler.parseDetail(html);

        assertThat(detail.content()).isEqualTo("附件：申报指南.docx");
    }

    @Test
    void skipsInlineScriptAndStyleWhenConvertingHtmlToText() {
        String text = MostNoticeCrawler.htmlToText(
                "<p>正文一</p><script>var a = '<p>假正文</p>';</script><STYLE>.x{color:red}</STYLE><div>正文二</div>");
        assertThat(text).contains("正文一").contains("正文二")
                .doesNotContain("假正文").doesNotContain("color:red").doesNotContain("script");
    }

    @Test
    void resolvesUrlsAndDetectsExternalLinks() {
        assertThat(crawler.listUrl(1)).isEqualTo("https://service.most.gov.cn/kjjh_tztg/");
        assertThat(crawler.listUrl(3)).isEqualTo("https://service.most.gov.cn/kjjh_tztg/index_3.html");
        assertThat(crawler.resolveUrl("/kjjh_tztg_all/20261224/5982.html"))
                .isEqualTo("https://service.most.gov.cn/kjjh_tztg_all/20261224/5982.html");
        assertThat(crawler.resolveUrl("https://example.com/a.html")).isEqualTo("https://example.com/a.html");
        assertThat(crawler.isExternal("https://service.most.gov.cn/kjjh_tztg_all/1.html")).isFalse();
        assertThat(crawler.isExternal("https://mp.weixin.qq.com/s/abc")).isTrue();
    }

    @Test
    void parsesChineseAndIsoDates() {
        assertThat(MostNoticeCrawler.parseDate("2026年12月24日")).isEqualTo(LocalDate.of(2026, 12, 24));
        assertThat(MostNoticeCrawler.parseDate("2026年1月5日")).isEqualTo(LocalDate.of(2026, 1, 5));
        assertThat(MostNoticeCrawler.parseDate("2026-12-24")).isEqualTo(LocalDate.of(2026, 12, 24));
        assertThat(MostNoticeCrawler.parseDate("发布时间：2025-03-09 10:00")).isEqualTo(LocalDate.of(2025, 3, 9));
        assertThat(MostNoticeCrawler.parseDate("2026年2月30日")).isNull();
        assertThat(MostNoticeCrawler.parseDate("")).isNull();
        assertThat(MostNoticeCrawler.parseDate(null)).isNull();
    }

    @Test
    void computesNextRunTimeForSixFieldCron() {
        LocalDateTime beforeEight = LocalDateTime.of(2026, 12, 25, 7, 0, 0);
        assertThat(MostNoticeCron.next("0 0 8 * * *", beforeEight)).isEqualTo(LocalDateTime.of(2026, 12, 25, 8, 0, 0));
        LocalDateTime atEight = LocalDateTime.of(2026, 12, 25, 8, 0, 0);
        assertThat(MostNoticeCron.next("0 0 8 * * *", atEight)).isEqualTo(LocalDateTime.of(2026, 12, 26, 8, 0, 0));
        assertThat(MostNoticeCron.next("0 0 */6 * * *", LocalDateTime.of(2026, 12, 25, 10, 47, 0)))
                .isEqualTo(LocalDateTime.of(2026, 12, 25, 12, 0, 0));
    }

    @Test
    void rejectsInvalidCronExpressionsWithReadableMessage() {
        assertThatThrownBy(() -> MostNoticeCron.parse("0 8 * * *"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("6 位");
        assertThatThrownBy(() -> MostNoticeCron.parse("0 0 25 * * *"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("cron 表达式无效");
        assertThatThrownBy(() -> MostNoticeCron.parse(" "))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void clampsProperties() {
        MostNoticeProperties props = new MostNoticeProperties("https://service.most.gov.cn/", -5, 1, 0, true);
        assertThat(props.baseUrl()).isEqualTo("https://service.most.gov.cn");
        assertThat(props.delayMs()).isZero();
        assertThat(props.timeoutSeconds()).isEqualTo(3);
        assertThat(props.retries()).isEqualTo(1);
    }
}
