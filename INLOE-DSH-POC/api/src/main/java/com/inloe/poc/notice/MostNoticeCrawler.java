package com.inloe.poc.notice;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;

/**
 * 科技部通知公告页面抓取与解析（纯 JDK HttpClient + 正则，不依赖第三方 HTML 解析库）。
 * 解析口径与脚本 most_crawler.py 一致：列表页表格行 + 详情页标题/发布时间/来源/正文。
 */
@Component
public class MostNoticeCrawler {

    private static final Logger log = LoggerFactory.getLogger(MostNoticeCrawler.class);

    private static final List<String> STOP_MARKERS = List.of(
            "<style", "<script", "<div id=\"jianrong\"",
            "<div class=\"layout_footer_bra\"", "<div id=\"copyright\"", "</body>");
    private static final Set<String> BLOCK_TAGS = Set.of(
            "p", "div", "tr", "li", "ul", "ol", "table", "section", "blockquote",
            "h1", "h2", "h3", "h4", "h5", "h6");

    private static final Pattern TOTAL_PAGES = Pattern.compile("共\\s*(\\d+)\\s*条记录\\s*(\\d+)\\s*/\\s*(\\d+)\\s*页");
    private static final Pattern ROW = Pattern.compile("<tr[^>]*>(.*?)</tr>", Pattern.DOTALL);
    private static final Pattern OPEN_W = Pattern.compile("openW\\('([^']+)'\\)");
    private static final Pattern TITLE_ATTR = Pattern.compile("title=\"([^\"]*)\"");
    private static final Pattern UNIT_ATTR = Pattern.compile("table_gkgs_unit\"\\s+title=\"([^\"]*)\"");
    private static final Pattern DATE_CELL = Pattern.compile("table_gkgs_date\">\\s*([^<]*?)\\s*<");
    private static final Pattern H1_TITLE = Pattern.compile(
            "<h1[^>]*class=\"[^\"]*article__title[^\"]*\"[^>]*>(.*?)</h1>", Pattern.DOTALL);
    private static final Pattern SUB_TITLE = Pattern.compile(
            "<p[^>]*class=\"[^\"]*article__subTitle[^\"]*\"[^>]*>(.*?)</p>", Pattern.DOTALL);
    private static final Pattern PUBLISH_DATE = Pattern.compile("发布时间[：:]\\s*<span[^>]*>(.*?)</span>", Pattern.DOTALL);
    private static final Pattern SOURCE = Pattern.compile("来源[：:]\\s*<span[^>]*>(.*?)</span>", Pattern.DOTALL);
    private static final Pattern CN_DATE = Pattern.compile("(\\d{4})\\s*年\\s*(\\d{1,2})\\s*月\\s*(\\d{1,2})\\s*日");
    private static final Pattern ISO_DATE = Pattern.compile("(\\d{4})-(\\d{1,2})-(\\d{1,2})");
    private static final Pattern CHARSET = Pattern.compile("charset=([^;\\s]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern TAG = Pattern.compile("<[^>]+>");
    private static final Pattern INLINE_SPACE = Pattern.compile("[ \\t\\u3000\\u00a0]+");
    private static final Pattern ANY_SPACE = Pattern.compile("\\s+");

    private final MostNoticeProperties props;
    private final HttpClient http;

    public MostNoticeCrawler(MostNoticeProperties props) {
        this.props = props;
        this.http = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(Duration.ofSeconds(Math.min(10, props.timeoutSeconds())))
                .build();
    }

    public record ListItem(String title, String path, String unit, String date) {
    }

    public record ListPage(List<ListItem> items, Integer totalPages) {
    }

    public record Detail(String title, String publishDate, String source, String content) {
    }

    public MostNoticeProperties props() {
        return props;
    }

    public String listUrl(int page) {
        return page <= 1 ? props.baseUrl() + "/kjjh_tztg/" : props.baseUrl() + "/kjjh_tztg/index_" + page + ".html";
    }

    public String resolveUrl(String path) {
        String p = path == null ? "" : path.trim();
        if (p.startsWith("http://") || p.startsWith("https://")) {
            return p;
        }
        return props.baseUrl() + (p.startsWith("/") ? p : "/" + p);
    }

    public boolean isExternal(String url) {
        try {
            return !URI.create(props.baseUrl()).getHost().equalsIgnoreCase(URI.create(url).getHost());
        } catch (RuntimeException e) {
            return true;
        }
    }

    public void sleepDelay() {
        if (props.delayMs() <= 0) {
            return;
        }
        try {
            Thread.sleep(props.delayMs());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("爬取被中断", e);
        }
    }

    public String fetch(String url) {
        Exception last = null;
        for (int attempt = 1; attempt <= props.retries(); attempt++) {
            try {
                HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                        .timeout(Duration.ofSeconds(props.timeoutSeconds()))
                        .header("User-Agent", "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 "
                                + "(KHTML, like Gecko) Chrome/120.0 Safari/537.36")
                        .header("Accept", "text/html,application/xhtml+xml,*/*;q=0.8")
                        .header("Accept-Language", "zh-CN,zh;q=0.9")
                        .header("Accept-Encoding", "identity")
                        .GET()
                        .build();
                HttpResponse<byte[]> response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
                int status = response.statusCode();
                if (status >= 400) {
                    throw new IOException("HTTP " + status);
                }
                String contentType = response.headers().firstValue("Content-Type").orElse("");
                return new String(response.body(), charsetOf(contentType));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("请求被中断: " + url, e);
            } catch (Exception e) {
                last = e;
                if (attempt < props.retries()) {
                    try {
                        Thread.sleep(1200L * attempt);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException("请求重试被中断: " + url, ie);
                    }
                }
            }
        }
        throw new IllegalStateException("请求失败(" + props.retries() + "次): " + url + " -> " + last, last);
    }

    private static Charset charsetOf(String contentType) {
        Matcher m = CHARSET.matcher(contentType == null ? "" : contentType);
        if (m.find()) {
            try {
                return Charset.forName(m.group(1).trim().replace("\"", ""));
            } catch (RuntimeException e) {
                log.debug("未知响应字符集 {}，回退 utf-8", m.group(1));
            }
        }
        return StandardCharsets.UTF_8;
    }

    public ListPage parseList(String html) {
        String page = html == null ? "" : html;
        Integer totalPages = null;
        Matcher tm = TOTAL_PAGES.matcher(page);
        if (tm.find()) {
            totalPages = Integer.valueOf(tm.group(3));
        }
        List<ListItem> items = new ArrayList<>();
        Matcher rm = ROW.matcher(page);
        while (rm.find()) {
            String row = rm.group(1);
            Matcher lm = OPEN_W.matcher(row);
            if (!lm.find()) {
                continue;
            }
            Matcher titleM = TITLE_ATTR.matcher(row);
            Matcher unitM = UNIT_ATTR.matcher(row);
            Matcher dateM = DATE_CELL.matcher(row);
            items.add(new ListItem(
                    titleM.find() ? HtmlUtils.htmlUnescape(titleM.group(1)).trim() : "",
                    lm.group(1).trim(),
                    unitM.find() ? HtmlUtils.htmlUnescape(unitM.group(1)).trim() : "",
                    dateM.find() ? dateM.group(1).trim() : ""));
        }
        return new ListPage(items, totalPages);
    }

    public Detail parseDetail(String html) {
        String page = html == null ? "" : html;
        String title = "";
        Matcher tm = H1_TITLE.matcher(page);
        if (tm.find()) {
            title = cleanInline(tm.group(1));
        }
        String publishDate = "";
        String source = "";
        Matcher sm = SUB_TITLE.matcher(page);
        if (sm.find()) {
            String sub = sm.group(1);
            Matcher dm = PUBLISH_DATE.matcher(sub);
            Matcher srcm = SOURCE.matcher(sub);
            if (dm.find()) {
                publishDate = cleanInline(dm.group(1));
            }
            if (srcm.find()) {
                source = cleanInline(srcm.group(1));
            }
        }
        String content = extractDivText(page, "article-body");
        if (content.isEmpty()) {
            content = extractDivText(page, "news_content_box");
            List<String> kept = new ArrayList<>();
            for (String line : content.split("\n")) {
                if (line.startsWith("[放大]") || line.startsWith("[还原]")
                        || line.startsWith("[缩小]") || line.startsWith("[打印]")) {
                    continue;
                }
                kept.add(line);
            }
            content = String.join("\n", kept);
        }
        return new Detail(title, publishDate, source, content);
    }

    /**
     * 提取 class 含指定 token 的 div 起、到页面底部公共区块（style/兼容弹窗/页脚）止的纯文本。
     * 不依赖 div 嵌套配对，兼容正文 div 提前闭合的瑕疵页面。
     */
    public String extractDivText(String pageHtml, String classToken) {
        if (pageHtml == null) {
            return "";
        }
        Pattern open = Pattern.compile("<div\\b[^>]*class=\"[^\"]*(?<![\\w-])"
                + Pattern.quote(classToken) + "(?![\\w-])[^\"]*\"[^>]*>");
        Matcher m = open.matcher(pageHtml);
        if (!m.find()) {
            return "";
        }
        int start = m.end();
        int end = pageHtml.length();
        for (String marker : STOP_MARKERS) {
            int pos = pageHtml.indexOf(marker, start);
            if (pos >= 0 && pos < end) {
                end = pos;
            }
        }
        String text = htmlToText(pageHtml.substring(start, end));
        List<String> lines = new ArrayList<>();
        for (String line : text.split("\n")) {
            String cleaned = INLINE_SPACE.matcher(line).replaceAll(" ").trim();
            if (!cleaned.isEmpty()) {
                lines.add(cleaned);
            }
        }
        return String.join("\n", lines);
    }

    /** HTML 片段转纯文本：块级标签与 br 换行，跳过 script/style，实体反转义。 */
    public static String htmlToText(String html) {
        StringBuilder out = new StringBuilder();
        int i = 0;
        int n = html.length();
        while (i < n) {
            char c = html.charAt(i);
            if (c != '<') {
                out.append(c);
                i++;
                continue;
            }
            int gt = html.indexOf('>', i + 1);
            if (gt < 0) {
                out.append(html.substring(i));
                break;
            }
            String inner = html.substring(i + 1, gt).trim();
            String lower = inner.toLowerCase(Locale.ROOT);
            String name = lower.split("[\\s/]", 2)[0];
            if ("script".equals(name) || "style".equals(name)) {
                int close = indexOfIgnoreCase(html, "</" + name, gt + 1);
                if (close >= 0) {
                    int closeGt = html.indexOf('>', close);
                    i = closeGt < 0 ? n : closeGt + 1;
                } else {
                    i = n;
                }
                continue;
            }
            if ("br".equals(name) || BLOCK_TAGS.contains(name)) {
                out.append('\n');
            }
            i = gt + 1;
        }
        return HtmlUtils.htmlUnescape(out.toString());
    }

    private static int indexOfIgnoreCase(String text, String needle, int from) {
        int limit = text.length() - needle.length();
        for (int i = Math.max(0, from); i <= limit; i++) {
            if (text.regionMatches(true, i, needle, 0, needle.length())) {
                return i;
            }
        }
        return -1;
    }

    public static String cleanInline(String raw) {
        if (raw == null) {
            return "";
        }
        String text = HtmlUtils.htmlUnescape(TAG.matcher(raw).replaceAll(""));
        return ANY_SPACE.matcher(text).replaceAll(" ").trim();
    }

    public static LocalDate parseDate(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        Matcher cn = CN_DATE.matcher(raw);
        if (cn.find()) {
            return safeDate(cn.group(1), cn.group(2), cn.group(3));
        }
        Matcher iso = ISO_DATE.matcher(raw);
        if (iso.find()) {
            return safeDate(iso.group(1), iso.group(2), iso.group(3));
        }
        return null;
    }

    private static LocalDate safeDate(String y, String m, String d) {
        try {
            return LocalDate.of(Integer.parseInt(y), Integer.parseInt(m), Integer.parseInt(d));
        } catch (RuntimeException e) {
            return null;
        }
    }
}
