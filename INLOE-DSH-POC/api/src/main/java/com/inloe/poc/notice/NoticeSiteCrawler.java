package com.inloe.poc.notice;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;

/**
 * 公开公示网站通用爬虫：礼程式抽取列表页锚点+日期，详情页抽取标题/发布日期/来源/正文。
 * 纯 JDK HttpClient + 正则，适配 TRS/政府网站常见列表页；不依赖第三方 HTML 解析库。
 */
@Component
public class NoticeSiteCrawler {

    private static final Logger log = LoggerFactory.getLogger(NoticeSiteCrawler.class);

    private static final Pattern META_TAG = Pattern.compile(
            "<meta\\b([^>]*)>", Pattern.CASE_INSENSITIVE);
    private static final Pattern ELEMENT_ATTR = Pattern.compile(
            "([a-zA-Z_:][\\w:.-]*)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"'=<>`]+))");
    private static final Pattern CHARSET_HEADER = Pattern.compile("charset=([^;\\s]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern CHARSET_META = Pattern.compile("charset\\s*=\\s*[\"']?([a-zA-Z0-9_-]+)");

    private static final Pattern JS_REDIRECT = Pattern.compile(
            "(?:window\\.)?location(?:\\.href)?\\s*=\\s*[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE);
    private static final Pattern JS_REPLACE = Pattern.compile(
            "(?:window\\.)?location\\.replace\\(\\s*[\"']([^\"']+)[\"']\\s*\\)", Pattern.CASE_INSENSITIVE);
    private static final Pattern META_REFRESH = Pattern.compile(
            "<meta\\b([^>]*)>", Pattern.CASE_INSENSITIVE);

    private static final Pattern HREF_ATTR = Pattern.compile(
            "(?<![\\w-])href\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))", Pattern.CASE_INSENSITIVE);
    private static final Pattern TITLE_ATTR = Pattern.compile(
            "(?<![\\w-])title\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')", Pattern.CASE_INSENSITIVE);
    private static final Pattern ONCLICK_QUOTED = Pattern.compile("'([^']+)'|\"([^\"]+)\"");
    private static final Pattern TAG_TOKEN = Pattern.compile(
            "<\\s*(/?)\\s*([a-zA-Z][\\w:-]*)\\b([^>]*)>", Pattern.DOTALL);
    private static final Pattern NEXT_ANCHOR = Pattern.compile("<a\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern HIDDEN_ATTR = Pattern.compile(
            "(?:^|\\s)hidden(?:\\s|$|=)", Pattern.CASE_INSENSITIVE);
    private static final List<String> VOID_TAGS = List.of(
            "area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta",
            "param", "source", "track", "wbr");
    private static final List<String> NOISE_CONTAINER_TOKENS = List.of(
            "nav", "navbar", "navigation", "menu", "header", "footer", "foot", "sidebar",
            "breadcrumb", "crumb", "friendlink", "friend-link", "logo", "toolbar", "share",
            "copyright", "leader", "ldxx", "jgld", "jgzn", "childlist", "topbar", "top-bar",
            "subnav", "sub-nav", "topnav", "top-nav", "mainnav", "main-nav", "sitenav",
            "site-nav", "search");

    private static final Pattern DATE_TEXT = Pattern.compile(
            "(?:(20\\d{2})\\s*[-/.年]\\s*(1[0-2]|0?[1-9])\\s*[-/.月]\\s*(3[01]|[12]\\d|0?[1-9])\\s*日?)");
    private static final Pattern URL_DATE_YMD = Pattern.compile("(20\\d{2})(0[1-9]|1[0-2])(0[1-9]|[12]\\d|3[01])");
    private static final Pattern URL_DATE_SLASH = Pattern.compile(
            "(20\\d{2})/(1[0-2]|0?[1-9])/(3[01]|[12]\\d|0?[1-9])(?:/|$)");
    private static final Pattern URL_DATE_DASH = Pattern.compile(
            "(20\\d{2})[-_](1[0-2]|0?[1-9])[-_](3[01]|[12]\\d|0?[1-9])(?:/|$|[-_.])");

    private static final Pattern SCRIPT_STYLE = Pattern.compile(
            "<(script|style|noscript)\\b[^>]*>.*?</\\1\\s*>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern HTML_COMMENT = Pattern.compile("<!--.*?-->", Pattern.DOTALL);
    private static final Pattern H1 = Pattern.compile("<h1\\b[^>]*>(.*?)</h1>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern TITLE_ELEMENT = Pattern.compile(
            "<title\\b[^>]*>(.*?)</title>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern PARAGRAPH = Pattern.compile(
            "<p\\b[^>]*>(.*?)</p>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern TAG = Pattern.compile("<[^>]+>");
    private static final Pattern INLINE_SPACE = Pattern.compile("[ \\t\\u3000\\u00a0]+");
    private static final Pattern ANY_SPACE = Pattern.compile("\\s+");
    private static final Pattern NUMERIC_ID = Pattern.compile(".*\\d{4,}.*");

    private static final List<String> SPECIFIC_CONTENT_TOKENS = List.of(
            "article-body", "news_content_box", "trs_editor_view", "trs_editor",
            "article-content", "article_content", "articleContent", "article-con",
            "content-text", "content_text", "detail-content", "detail_content",
            "detail_content_box", "pages_content", "page_content", "xl-content", "xl_content",
            "main-txt", "mainTxt", "zoom_con", "zoom");
    private static final List<String> GENERIC_CONTENT_TOKENS = List.of(
            "content", "article", "detail", "text", "main", "body");

    private static final List<String> NAV_TITLES = List.of(
            "首页", "上一页", "下一页", "尾页", "末页", "返回", "更多", "网站地图", "联系我们",
            "关于我们", "版权声明", "隐私声明", "无障碍", "无障碍浏览", "登录", "注册", "智能问答",
            "站内搜索", "高级搜索", "政务公开", "信息公开", "政府信息公开", "信息公开指南",
            "信息公开制度", "信息公开年报", "依申请公开", "法定主动公开", "重点领域信息公开",
            "通知公告", "政策文件", "政策法规", "政策解读", "回应关切", "工作动态", "新闻中心",
            "专题专栏", "互动交流", "办事服务", "政务服务", "数据开放", "在线访谈", "征集调查",
            "领导信息", "机构职能", "内设机构", "规划计划", "财政信息", "政府采购", "人事信息",
            "建议提案", "网站年度报表", "政府网站工作年度报表", "适老化", "关怀版", "国务院客户端",
            "政务新媒体", "全国一体化", "English", "繁体", "长者模式", "手机版", "微信", "微博",
            "打印", "关闭", "收藏", "分享", "字体", "大", "中", "小");

    private static final List<String> BOILERPLATE_PREFIXES = List.of(
            "【打印", "【关闭", "[打印", "[关闭", "打印本页", "关闭窗口", "扫一扫在手机",
            "分享到", "【字体", "字体：", "字号：", "上一篇", "下一篇", "相关链接", "相关信息",
            "返回顶部", "网站声明", "版权所有", "主办单位", "技术支持", "ICP备", "京ICP", "访问量",
            "当前位置", "您的位置", "责任编辑");

    private static final Pattern PUBLISH_DATE_LABEL = Pattern.compile(
            "发布时间|发布日期|公开日期|公开时间|信息发布时间|时间");
    private static final Pattern ISSUE_DATE_LABEL = Pattern.compile(
            "成文日期|发文日期|发文时间|印发日期");

    private static final Pattern SOURCE_LABEL = Pattern.compile(
            "(?:信息来源|来源单位|发布机构|发布单位|供稿单位|来源)\\s*[：:]");

    private static final Pattern ATTACHMENT_EXT = Pattern.compile(
            "\\.(?:pdf|docx?|xlsx?|xlsm|pptx?|wps|ofd|zip|rar|7z|gz|tar|txt|csv|et|dps)(?:$|[?#&])",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern HANWEB_UNIT_SCRIPT = Pattern.compile(
            "<script\\b[^>]*unitbuild\\.js[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern HANWEB_QUERY_PAIR = Pattern.compile("'([^']+)'\\s*:\\s*'([^']*)'");
    private static final Pattern EMBEDDED_ARTICLE_LIST = Pattern.compile("articleList\\s*:\\s*\\[");
    private static final Pattern JSON_AJAX_ENDPOINT = Pattern.compile(
            "(?i)(?:url|articleJson)\\\"?\\s*:\\s*['\"]([^'\"\\s]+\\.json(?:\\?[^'\"\\s]*)?)['\"]");
    private static final Pattern IFRAME_CONTAINER = Pattern.compile("id\\s*=\\s*[\"']iframe[\"']", Pattern.CASE_INSENSITIVE);
    private static final Pattern JQUERY_LOAD = Pattern.compile("\\.load\\s*\\(", Pattern.CASE_INSENSITIVE);
    private static final ObjectMapper JSON = new ObjectMapper();

    public static boolean isAttachmentUrl(String url) {
        if (url == null || url.isBlank()) {
            return false;
        }
        try {
            URI uri = URI.create(url);
            String path = uri.getPath();
            if (path != null && ATTACHMENT_EXT.matcher(path).find()) {
                return true;
            }
            String query = uri.getRawQuery();
            if (query != null && !query.isBlank()) {
                String decoded;
                try {
                    decoded = URLDecoder.decode(query, StandardCharsets.UTF_8);
                } catch (RuntimeException e) {
                    decoded = query;
                }
                if (ATTACHMENT_EXT.matcher(decoded).find()) {
                    return true;
                }
            }
        } catch (RuntimeException ignored) {
            // 非法 URI 时退回原始字符串判断
        }
        return ATTACHMENT_EXT.matcher(url).find();
    }

    private final NoticeSiteProperties props;
    private final HttpClient http;
    private final NoticeBrowserRenderer browser;

    public NoticeSiteCrawler(NoticeSiteProperties props) {
        this.props = props;
        HttpClient.Builder clientBuilder = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(Duration.ofSeconds(Math.min(10, props.timeoutSeconds())));
        ProxySelector proxySelector = buildProxySelector(props);
        if (proxySelector != null) {
            clientBuilder.proxy(proxySelector);
        }
        this.http = clientBuilder.build();
        this.browser = new NoticeBrowserRenderer(props);
    }

    private static ProxySelector buildProxySelector(NoticeSiteProperties props) {
        String proxyUrl = props.proxyUrl();
        if (proxyUrl.isEmpty()) {
            return null;
        }
        URI proxy = URI.create(proxyUrl);
        String host = proxy.getHost();
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("公告抓取代理地址不合法：" + proxyUrl);
        }
        int port = proxy.getPort() > 0 ? proxy.getPort() : ("https".equalsIgnoreCase(proxy.getScheme()) ? 443 : 80);
        InetSocketAddress address = InetSocketAddress.createUnresolved(host, port);
        Set<String> hosts = parseProxyHosts(props.proxyHosts());
        if (hosts.isEmpty()) {
            return ProxySelector.of(address);
        }
        return new ProxySelector() {
            @Override
            public List<Proxy> select(URI uri) {
                String target = uri == null ? null : uri.getHost();
                if (target == null) {
                    return List.of(Proxy.NO_PROXY);
                }
                String normalized = target.toLowerCase(Locale.ROOT);
                for (String item : hosts) {
                    if (normalized.equals(item) || normalized.endsWith("." + item)) {
                        return List.of(new Proxy(Proxy.Type.HTTP, address));
                    }
                }
                return List.of(Proxy.NO_PROXY);
            }

            @Override
            public void connectFailed(URI uri, java.net.SocketAddress sa, IOException ioe) {
                log.warn("公告抓取代理连接失败 uri={} proxy={}:{}", uri, host, port);
            }
        };
    }

    private static Set<String> parseProxyHosts(String raw) {
        Set<String> hosts = new HashSet<>();
        if (raw == null || raw.isBlank()) {
            return hosts;
        }
        for (String part : raw.split(",")) {
            String item = part.trim().toLowerCase(Locale.ROOT);
            if (item.startsWith(".")) {
                item = item.substring(1);
            }
            if (!item.isEmpty()) {
                hosts.add(item);
            }
        }
        return hosts;
    }

    public record ListItem(String title, String url, LocalDate date) {
    }

    public record Detail(String title, LocalDate publishDate, String source, String content) {
    }

    public record Fetched(String finalUrl, String html, boolean rendered) {
        public Fetched(String finalUrl, String html) {
            this(finalUrl, html, false);
        }
    }

    public boolean browserEnabled() {
        return browser.isEnabled();
    }

    private record RawResponse(String finalUrl, String html) {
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

    public Fetched fetch(String url) {
        return fetch(url, props.retries());
    }

    public Fetched fetch(String url, int retries) {
        try {
            return fetchHttp(url, retries);
        } catch (RuntimeException e) {
            if (!browser.isEnabled() || isBinaryRejection(e)) {
                throw e;
            }
            log.info("HTTP 抓取失败，切换浏览器兜底 url={} reason={}", url, truncateMessage(e.getMessage()));
            try {
                return fetchRendered(url);
            } catch (RuntimeException browserError) {
                throw new IllegalStateException(e.getMessage() + "；" + browserError.getMessage(), e);
            }
        }
    }

    public Fetched fetchRendered(String url) {
        NoticeBrowserRenderer.Rendered rendered = browser.render(normalizeUrl(url));
        return new Fetched(rendered.finalUrl(), rendered.html(), true);
    }

    private Fetched fetchHttp(String url, int retries) {
        String current = normalizeUrl(url);
        for (int hop = 0; hop < 4; hop++) {
            RawResponse response = fetchOnce(current, Math.max(1, retries));
            String redirect = detectClientRedirect(response.html());
            if (redirect != null && redirect.length() > 0 && hop < 3) {
                String next = resolveUrl(response.finalUrl(), redirect);
                if (next != null && !next.equals(current) && !next.equals(response.finalUrl())) {
                    current = next;
                    continue;
                }
            }
            return new Fetched(response.finalUrl(), response.html(), false);
        }
        throw new IllegalStateException("跳转次数过多: " + url);
    }

    private static boolean isBinaryRejection(Throwable error) {
        Throwable cur = error;
        while (cur != null) {
            String msg = cur.getMessage();
            if (msg != null && msg.startsWith("非网页内容")) {
                return true;
            }
            cur = cur.getCause();
        }
        return false;
    }

    private static String siteReferer(URI uri) {
        String scheme = uri.getScheme();
        if (scheme == null || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https"))) {
            return "";
        }
        String authority = uri.getRawAuthority();
        if (authority == null || authority.isBlank()) {
            return "";
        }
        return scheme + "://" + authority + "/";
    }

    private static String truncateMessage(String text) {
        if (text == null) {
            return "";
        }
        String oneLine = text.replaceAll("\\s+", " ").trim();
        return oneLine.length() <= 240 ? oneLine : oneLine.substring(0, 240);
    }

    private RawResponse fetchOnce(String url, int retries) {
        Exception last = null;
        for (int attempt = 1; attempt <= retries; attempt++) {
            try {
                URI uri = URI.create(url);
                HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                        .timeout(Duration.ofSeconds(props.timeoutSeconds()))
                        .header("User-Agent", "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 "
                                + "(KHTML, like Gecko) Chrome/120.0 Safari/537.36")
                        .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                        .header("Accept-Language", "zh-CN,zh;q=0.9")
                        .header("Accept-Encoding", "identity");
                String referer = siteReferer(uri);
                if (!referer.isEmpty()) {
                    builder.header("Referer", referer);
                }
                HttpRequest request = builder.GET().build();
                HttpResponse<byte[]> response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
                int status = response.statusCode();
                if (status >= 400) {
                    throw new IOException("HTTP " + status);
                }
                String contentType = response.headers().firstValue("Content-Type").orElse("");
                if (isBinaryContentType(contentType)) {
                    throw new IllegalStateException("非网页内容(" + contentType + "): " + url);
                }
                String html = decode(response.body(), contentType);
                return new RawResponse(response.uri().toString(), html);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("请求被中断: " + url, e);
            } catch (Exception e) {
                if (e instanceof IllegalStateException ise && ise.getMessage() != null
                        && ise.getMessage().startsWith("非网页内容")) {
                    throw ise;
                }
                last = e;
                if (attempt < retries) {
                    try {
                        Thread.sleep(800L * attempt);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException("请求重试被中断: " + url, ie);
                    }
                }
            }
        }
        throw new IllegalStateException("请求失败(" + retries + "次): " + url + " -> " + last, last);
    }

    private static String normalizeUrl(String url) {
        String u = url == null ? "" : url.trim();
        if (u.startsWith("//")) {
            return "https:" + u;
        }
        return u;
    }

    private static boolean isBinaryContentType(String contentType) {
        if (contentType == null || contentType.isBlank()) {
            return false;
        }
        String ct = contentType.toLowerCase();
        return ct.contains("application/pdf") || ct.contains("msword") || ct.contains("ms-excel")
                || ct.contains("spreadsheet") || ct.contains("presentation") || ct.contains("octet-stream")
                || ct.contains("zip") || ct.contains("rar") || ct.contains("compressed")
                || ct.contains("image/") || ct.contains("audio/") || ct.contains("video/");
    }

    private static String decode(byte[] body, String contentType) {
        Charset charset = charsetFromHeader(contentType);
        if (charset == null) {
            charset = sniffCharset(body);
        }
        String text = new String(body, charset);
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
            text = text.substring(1);
        }
        return text;
    }

    private static Charset charsetFromHeader(String contentType) {
        Matcher m = CHARSET_HEADER.matcher(contentType == null ? "" : contentType);
        if (m.find()) {
            return mapCharset(m.group(1));
        }
        return null;
    }

    private static Charset sniffCharset(byte[] body) {
        int n = Math.min(body.length, 4096);
        String head = new String(body, 0, n, StandardCharsets.ISO_8859_1).toLowerCase(Locale.ROOT);
        Matcher m = CHARSET_META.matcher(head);
        if (m.find()) {
            Charset cs = mapCharset(m.group(1));
            if (cs != null) {
                return cs;
            }
        }
        return StandardCharsets.UTF_8;
    }

    private static Charset mapCharset(String raw) {
        String name = raw == null ? "" : raw.trim().replace("\"", "").replace("'", "").toLowerCase(Locale.ROOT);
        if (name.isEmpty()) {
            return null;
        }
        if (name.startsWith("gb")) {
            return Charset.forName("GB18030");
        }
        if (name.equals("utf8") || name.equals("utf-8")) {
            return StandardCharsets.UTF_8;
        }
        try {
            return Charset.forName(name);
        } catch (RuntimeException e) {
            log.debug("未知字符集 {}，回退 utf-8", raw);
            return null;
        }
    }

    private static String detectClientRedirect(String html) {
        if (html == null || html.length() > 6000) {
            return null;
        }
        Matcher m = META_REFRESH.matcher(html);
        while (m.find()) {
            Map<String, String> attrs = parseAttrs(m.group(1));
            String httpEquiv = attrs.getOrDefault("http-equiv", "").toLowerCase(Locale.ROOT);
            if (httpEquiv.equals("refresh")) {
                String content = attrs.getOrDefault("content", "");
                Matcher url = Pattern.compile("url\\s*=\\s*([^;\\s]+)", Pattern.CASE_INSENSITIVE).matcher(content);
                if (url.find()) {
                    return HtmlUtils.htmlUnescape(url.group(1)).trim();
                }
            }
        }
        Matcher js = JS_REDIRECT.matcher(html);
        if (js.find()) {
            return js.group(1).trim();
        }
        Matcher rep = JS_REPLACE.matcher(html);
        if (rep.find()) {
            return rep.group(1).trim();
        }
        return null;
    }

    public List<ListItem> parseList(String html, String baseUrl, int maxItems) {
        List<ListItem> items = new ArrayList<>();
        if (html == null || html.isBlank()) {
            return items;
        }
        int limit = Math.max(1, maxItems);
        String scanHtml = maskNonMarkup(html);
        RegionScanner regions = new RegionScanner(scanHtml);
        List<Candidate> candidates = new ArrayList<>();
        int order = 0;
        for (AnchorSpan anchor : scanAnchors(scanHtml)) {
            String attrsRaw = anchor.attrsRaw();
            String inner = anchor.inner();
            Map<String, String> attrs = parseAttrs(attrsRaw);
            String href = extractAnchorUrl(attrs);
            if (href == null) {
                continue;
            }
            String resolved = stripFragment(resolveUrl(baseUrl, href));
            if (resolved == null) {
                continue;
            }
            boolean external = isExternal(baseUrl, resolved);
            if (!external && !isArticleLikeUrl(resolved, baseUrl)) {
                continue;
            }
            if (external && !isExternalArticleLikeUrl(resolved)) {
                continue;
            }
            String anchorText = cleanInline(inner);
            String titleAttr = HtmlUtils.htmlUnescape(matchAttr(TITLE_ATTR, attrsRaw)).trim();
            LocalDate visibleDate = extractDate(anchorText);
            if (visibleDate == null) {
                visibleDate = extractDate(itemTextAfter(scanHtml, anchor.end()));
            }
            if (visibleDate == null) {
                visibleDate = extractDate(itemTextBefore(scanHtml, anchor.start()));
            }
            LocalDate urlDate = dateFromUrl(resolved);
            LocalDate date = visibleDate != null ? visibleDate : urlDate;
            String title = chooseTitle(anchorText, titleAttr);
            if (title.length() < 6 || isNavTitle(title)) {
                continue;
            }
            boolean listContext = inListItemContext(scanHtml, anchor.start());
            if (date == null && (external || !listContext)) {
                continue;
            }
            boolean noise = regions.noiseAt(anchor.start()) || isHiddenAttrs(attrs)
                    || HIDDEN_ATTR.matcher(attrsRaw).find();
            boolean attachment = isAttachmentUrl(resolved);
            candidates.add(new Candidate(new ListItem(title, resolved, date),
                    noise, attachment, visibleDate != null, date != null, listContext, external, order++));
        }
        RegionScanner onclickRegions = new RegionScanner(scanHtml);
        Matcher tm = TAG_TOKEN.matcher(scanHtml);
        while (tm.find()) {
            if ("/".equals(tm.group(1))) {
                continue;
            }
            String tagName = tm.group(2).toLowerCase(Locale.ROOT);
            if ("a".equals(tagName) || VOID_TAGS.contains(tagName)) {
                continue;
            }
            String attrsRaw = tm.group(3) == null ? "" : tm.group(3);
            if (!attrsRaw.toLowerCase(Locale.ROOT).contains("onclick")) {
                continue;
            }
            Map<String, String> attrs = parseAttrs(attrsRaw);
            String href = extractOnclickUrl(attrs.get("onclick"));
            if (href == null) {
                continue;
            }
            String resolved = stripFragment(resolveUrl(baseUrl, href));
            if (resolved == null) {
                continue;
            }
            boolean external = isExternal(baseUrl, resolved);
            if (!external && !isArticleLikeUrl(resolved, baseUrl)) {
                continue;
            }
            if (external && !isExternalArticleLikeUrl(resolved)) {
                continue;
            }
            String title = cleanTitle(HtmlUtils.htmlUnescape(attrs.getOrDefault("title", "")), "");
            if (title.length() < 6 || isNavTitle(title)) {
                continue;
            }
            LocalDate visibleDate = extractDate(itemTextAfter(scanHtml, tm.end()));
            if (visibleDate == null) {
                visibleDate = extractDate(itemTextBefore(scanHtml, tm.start()));
            }
            LocalDate urlDate = dateFromUrl(resolved);
            LocalDate date = visibleDate != null ? visibleDate : urlDate;
            if (date == null) {
                continue;
            }
            boolean listContext = inListItemContext(scanHtml, tm.start());
            boolean noise = onclickRegions.noiseAt(tm.start()) || isHiddenAttrs(attrs)
                    || HIDDEN_ATTR.matcher(attrsRaw).find();
            boolean attachment = isAttachmentUrl(resolved);
            candidates.add(new Candidate(new ListItem(title, resolved, date),
                    noise, attachment, visibleDate != null, true, listContext, external, order++));
        }
        if (candidates.isEmpty()) {
            return items;
        }
        if (candidates.stream().anyMatch(c -> !c.noise())) {
            candidates.removeIf(Candidate::noise);
        }
        if (candidates.stream().anyMatch(c -> !c.attachment())) {
            candidates.removeIf(Candidate::attachment);
        }
        if (candidates.stream().anyMatch(Candidate::dated)) {
            candidates.removeIf(c -> !c.dated());
        }
        candidates.sort(Comparator.comparingInt(NoticeSiteCrawler::candidateScore)
                .thenComparing(c -> c.item().date(), Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparingInt(Candidate::order));
        Set<String> emitted = new HashSet<>();
        for (Candidate c : candidates) {
            if (items.size() >= limit) {
                break;
            }
            if (emitted.add(c.item().url())) {
                items.add(c.item());
            }
        }
        return items;
    }

    private record Candidate(ListItem item, boolean noise, boolean attachment, boolean visibleDate,
            boolean dated, boolean listContext, boolean external, int order) {
    }

    private static int candidateScore(Candidate c) {
        int score = c.visibleDate() ? 0 : (c.dated() ? 20 : 40);
        if (!c.listContext()) {
            score += 5;
        }
        if (c.external()) {
            score += 10;
        }
        return score;
    }

    private static final class RegionScanner {
        private final String html;
        private final Matcher tagMatcher;
        private final Deque<TagFrame> stack = new ArrayDeque<>();
        private int cursor = 0;
        private int noiseDepth = 0;

        private RegionScanner(String scanHtml) {
            this.html = scanHtml;
            this.tagMatcher = TAG_TOKEN.matcher(scanHtml);
        }

        private boolean noiseAt(int pos) {
            while (cursor < pos) {
                tagMatcher.region(cursor, html.length());
                if (!tagMatcher.find() || tagMatcher.start() >= pos) {
                    break;
                }
                cursor = tagMatcher.end();
                boolean closing = "/".equals(tagMatcher.group(1));
                String name = tagMatcher.group(2).toLowerCase(Locale.ROOT);
                String attrsRaw = tagMatcher.group(3) == null ? "" : tagMatcher.group(3);
                if (closing) {
                    popTo(name);
                    continue;
                }
                boolean selfClosing = attrsRaw.trim().endsWith("/");
                if (selfClosing || VOID_TAGS.contains(name)) {
                    continue;
                }
                Map<String, String> attrs = parseAttrs(attrsRaw);
                boolean noisy = isNoiseContainer(name, attrs, attrsRaw);
                stack.push(new TagFrame(name, noisy));
                if (noisy) {
                    noiseDepth++;
                }
            }
            return noiseDepth > 0;
        }

        private void popTo(String name) {
            boolean present = false;
            for (TagFrame frame : stack) {
                if (frame.name().equals(name)) {
                    present = true;
                    break;
                }
            }
            if (!present) {
                return;
            }
            while (!stack.isEmpty()) {
                TagFrame frame = stack.pop();
                if (frame.noisy()) {
                    noiseDepth--;
                }
                if (frame.name().equals(name)) {
                    break;
                }
            }
        }

        private record TagFrame(String name, boolean noisy) {
        }
    }

    private static boolean isNoiseContainer(String tagName, Map<String, String> attrs, String attrsRaw) {
        if (List.of("nav", "header", "footer", "aside").contains(tagName)) {
            return true;
        }
        if (isHiddenAttrs(attrs) || HIDDEN_ATTR.matcher(attrsRaw == null ? "" : attrsRaw).find()) {
            return true;
        }
        String idClass = (attrs.getOrDefault("class", "") + " " + attrs.getOrDefault("id", ""))
                .toLowerCase(Locale.ROOT);
        if (idClass.isBlank()) {
            return false;
        }
        for (String token : NOISE_CONTAINER_TOKENS) {
            if (idClass.contains(token)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isHiddenAttrs(Map<String, String> attrs) {
        String style = attrs.getOrDefault("style", "").toLowerCase(Locale.ROOT).replace(" ", "");
        if (style.contains("display:none") || style.contains("visibility:hidden")) {
            return true;
        }
        if ("true".equalsIgnoreCase(attrs.getOrDefault("aria-hidden", ""))) {
            return true;
        }
        return attrs.containsKey("hidden");
    }

    private static String extractAnchorUrl(Map<String, String> attrs) {
        for (String key : List.of("href", "data-url", "data-href", "data-link")) {
            String raw = attrs.get(key);
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String candidate = HtmlUtils.htmlUnescape(raw).trim();
            String lower = candidate.toLowerCase(Locale.ROOT);
            if (candidate.isEmpty() || candidate.startsWith("#") || lower.startsWith("javascript")
                    || lower.startsWith("mailto:") || lower.startsWith("tel:")) {
                continue;
            }
            return candidate;
        }
        return extractOnclickUrl(attrs.get("onclick"));
    }

    private static String extractOnclickUrl(String onclick) {
        if (onclick == null || onclick.isBlank()) {
            return null;
        }
        Matcher q = ONCLICK_QUOTED.matcher(onclick);
        while (q.find()) {
            String candidate = HtmlUtils.htmlUnescape(firstNonBlank(q.group(1), q.group(2), "")).trim();
            String lower = candidate.toLowerCase(Locale.ROOT);
            if (candidate.isEmpty() || candidate.startsWith("#") || lower.startsWith("javascript")) {
                continue;
            }
            if (lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("/")
                    || lower.contains(".html") || lower.contains(".shtml") || lower.contains(".htm")) {
                return candidate;
            }
        }
        return null;
    }

    private record AnchorSpan(int start, int end, String attrsRaw, String inner) {
    }

    private static List<AnchorSpan> scanAnchors(String html) {
        List<AnchorSpan> anchors = new ArrayList<>();
        int length = html.length();
        int cursor = 0;
        while (cursor < length) {
            int start = indexOfIgnoreCase(html, "<a", cursor, length);
            if (start < 0) {
                break;
            }
            int nameEnd = start + 2;
            if (nameEnd < length) {
                char c = html.charAt(nameEnd);
                if (!Character.isWhitespace(c) && c != '>' && c != '/') {
                    cursor = nameEnd;
                    continue;
                }
            }
            int tagEnd = findTagEnd(html, nameEnd);
            if (tagEnd < 0) {
                break;
            }
            int openEnd = tagEnd + 1;
            int close = indexOfIgnoreCase(html, "</a", openEnd, length);
            if (close < 0) {
                break;
            }
            int closeEnd = html.indexOf('>', close + 3);
            if (closeEnd < 0) {
                break;
            }
            String attrsRaw = html.substring(nameEnd, tagEnd);
            String inner = html.substring(openEnd, close);
            anchors.add(new AnchorSpan(start, closeEnd + 1, attrsRaw, inner));
            cursor = closeEnd + 1;
        }
        return anchors;
    }

    private static int findTagEnd(String html, int from) {
        char quote = 0;
        int limit = Math.min(html.length(), from + 20_000);
        for (int i = from; i < limit; i++) {
            char c = html.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                }
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '>') {
                return i;
            }
        }
        int fallback = html.indexOf('>', from);
        return fallback >= 0 && fallback < limit ? fallback : -1;
    }

    private static String maskNonMarkup(String html) {
        StringBuilder masked = new StringBuilder(html);
        maskMarkupBlock(masked, html, "<!--", "-->", false);
        maskMarkupBlock(masked, html, "<script", "</script>", true);
        maskMarkupBlock(masked, html, "<style", "</style>", true);
        maskMarkupBlock(masked, html, "<noscript", "</noscript>", true);
        return masked.toString();
    }

    private static void maskMarkupBlock(StringBuilder sb, String html, String open, String close, boolean tag) {
        int from = 0;
        while (from < html.length()) {
            int start = tag ? findOpenTag(html, open, from) : indexOfIgnoreCase(html, open, from, html.length());
            if (start < 0) {
                break;
            }
            int closeStart = indexOfIgnoreCase(html, close, start + open.length(), html.length());
            int end;
            if (closeStart < 0) {
                end = html.length();
            } else if ("-->".equals(close)) {
                end = closeStart + close.length();
            } else {
                int gt = html.indexOf('>', closeStart + close.length());
                end = gt >= 0 ? gt + 1 : html.length();
            }
            for (int i = start; i < end; i++) {
                sb.setCharAt(i, ' ');
            }
            from = Math.max(end, start + 1);
        }
    }

    private static int findOpenTag(String html, String tag, int from) {
        int cursor = from;
        while (cursor < html.length()) {
            int pos = indexOfIgnoreCase(html, tag, cursor, html.length());
            if (pos < 0) {
                return -1;
            }
            int after = pos + tag.length();
            if (after >= html.length()) {
                return pos;
            }
            char c = html.charAt(after);
            if (Character.isWhitespace(c) || c == '>' || c == '/') {
                return pos;
            }
            cursor = after;
        }
        return -1;
    }

    private static String itemTextAfter(String html, int from) {
        if (from >= html.length()) {
            return "";
        }
        int limit = Math.min(html.length(), from + 280);
        Matcher nextAnchor = NEXT_ANCHOR.matcher(html);
        nextAnchor.region(from, limit);
        if (nextAnchor.find()) {
            limit = Math.min(limit, nextAnchor.start());
        }
        for (String marker : List.of("</li>", "</tr>", "</dd>", "</article>", "</ul>", "</tbody>", "</table>")) {
            int pos = indexOfIgnoreCase(html, marker, from, limit);
            if (pos >= 0) {
                limit = Math.min(limit, pos);
            }
        }
        return cleanInline(html.substring(from, Math.max(from, limit)));
    }

    private static String itemTextBefore(String html, int anchorStart) {
        if (anchorStart <= 0) {
            return "";
        }
        int from = Math.max(0, anchorStart - 180);
        int start = from;
        for (String marker : List.of("<li", "<tr", "<dd", "<article", "</li>", "</tr>", "</dd>",
                "</article>", "</a>")) {
            int pos = lastIndexOfIgnoreCase(html, marker, from, anchorStart);
            if (pos >= 0) {
                start = Math.max(start, pos + marker.length());
            }
        }
        return cleanInline(html.substring(Math.min(start, anchorStart), anchorStart));
    }

    private static int indexOfIgnoreCase(String haystack, String needle, int from, int to) {
        int max = Math.min(haystack.length(), to) - needle.length();
        for (int i = Math.max(0, from); i <= max; i++) {
            if (haystack.regionMatches(true, i, needle, 0, needle.length())) {
                return i;
            }
        }
        return -1;
    }

    private static int lastIndexOfIgnoreCase(String haystack, String needle, int from, int to) {
        int start = Math.min(to, haystack.length()) - needle.length();
        for (int i = start; i >= Math.max(0, from); i--) {
            if (haystack.regionMatches(true, i, needle, 0, needle.length())) {
                return i;
            }
        }
        return -1;
    }

    /**
     * 大汉 CMS（Hanweb）等站点列表由 unitbuild.js 异步渲染，列表 HTML 不在首屏源码中。
     * 识别页面中的 unitbuild 脚本配置，取其动态接口结果再按普通列表解析。
     */
    public List<ListItem> parseDynamicList(String html, String baseUrl, int maxItems) {
        for (String target : dynamicListUrls(html, baseUrl)) {
            try {
                RawResponse resp = fetchOnce(target, Math.max(1, props.retries()));
                JsonNode root = JSON.readTree(resp.html());
                JsonNode node = root.path("data").path("html");
                String fragment = node.isTextual() ? node.asText() : "";
                if (!fragment.isBlank()) {
                    List<ListItem> items = parseList(fragment, baseUrl, maxItems);
                    if (!items.isEmpty()) {
                        return items;
                    }
                    continue;
                }
                JsonNode array = root.isArray() ? root : root.path("data");
                if (array.isArray()) {
                    List<ListItem> items = itemsFromJsonArray(array, baseUrl, maxItems);
                    if (!items.isEmpty()) {
                        return items;
                    }
                }
            } catch (Exception e) {
                log.debug("动态列表接口解析失败 {}: {}", target, e.toString());
            }
        }
        return List.of();
    }

    static List<String> dynamicListUrls(String html, String baseUrl) {
        List<String> urls = new ArrayList<>();
        if (html == null || html.isBlank()) {
            return urls;
        }
        Matcher m = HANWEB_UNIT_SCRIPT.matcher(html);
        while (m.find()) {
            Map<String, String> attrs = parseAttrs(m.group(0));
            String endpoint = attrs.get("url");
            String queryData = attrs.get("querydata");
            if (endpoint == null || endpoint.isBlank() || queryData == null || queryData.isBlank()) {
                continue;
            }
            String target = resolveUrl(baseUrl, HtmlUtils.htmlUnescape(endpoint).trim());
            if (target == null) {
                continue;
            }
            StringBuilder qs = new StringBuilder();
            Matcher qm = HANWEB_QUERY_PAIR.matcher(queryData);
            while (qm.find()) {
                if (qs.length() > 0) {
                    qs.append('&');
                }
                qs.append(URLEncoder.encode(qm.group(1), StandardCharsets.UTF_8)).append('=')
                        .append(URLEncoder.encode(HtmlUtils.htmlUnescape(qm.group(2)), StandardCharsets.UTF_8));
            }
            if (qs.length() == 0) {
                continue;
            }
            urls.add(target + (target.contains("?") ? "&" : "?") + qs);
        }
        List<String> jsonEndpoints = new ArrayList<>();
        Matcher jm = JSON_AJAX_ENDPOINT.matcher(html);
        while (jm.find()) {
            String target = resolveUrl(baseUrl, HtmlUtils.htmlUnescape(jm.group(1)).trim());
            if (target != null && !jsonEndpoints.contains(target)) {
                jsonEndpoints.add(target);
            }
        }
        if (!jsonEndpoints.isEmpty()) {
            String baseDir = directoryPath(baseUrl);
            List<String> preferred = new ArrayList<>();
            for (String endpoint : jsonEndpoints) {
                if (!baseDir.isEmpty() && endpoint.contains(baseDir)) {
                    preferred.add(endpoint);
                }
            }
            urls.addAll(preferred.isEmpty() ? jsonEndpoints : preferred);
        }
        return urls;
    }

    private static String directoryPath(String url) {
        if (url == null) {
            return "";
        }
        try {
            String path = URI.create(url).getPath();
            if (path == null) {
                return "";
            }
            int slash = path.lastIndexOf('/');
            return slash < 0 ? "" : path.substring(0, slash + 1);
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * 部分站点把列表数据直接内嵌在页面脚本的 articleList 数组中（如江西政务网站群），
     * 此时首屏没有文章锚点，改从脚本数据中取标题/日期/链接。
     */
    public List<ListItem> parseEmbeddedList(String html, String baseUrl, int maxItems) {
        if (html == null || html.isBlank()) {
            return List.of();
        }
        int limit = Math.max(1, maxItems);
        Matcher m = EMBEDDED_ARTICLE_LIST.matcher(html);
        while (m.find()) {
            String arrayText = extractBalancedArray(html, m.end() - 1);
            if (arrayText == null) {
                continue;
            }
            try {
                JsonNode root = JSON.readTree(arrayText);
                if (!root.isArray()) {
                    continue;
                }
                List<ListItem> items = itemsFromJsonArray(root, baseUrl, limit);
                if (!items.isEmpty()) {
                    return items;
                }
            } catch (Exception e) {
                log.debug("内嵌列表数据解析失败 {}: {}", baseUrl, e.toString());
            }
        }
        String records = extractRecordsetFragments(html);
        if (!records.isEmpty()) {
            List<ListItem> items = parseList(records, baseUrl, limit);
            if (!items.isEmpty()) {
                return items;
            }
        }
        return List.of();
    }

    /**
     * 大汉等政务网站群用 &lt;script type="text/xml"&gt; 包裹列表数据，每条记录为
     * &lt;record&gt;&lt;![CDATA[&lt;li&gt;...&lt;/li&gt;]]&gt;&lt;/record&gt;。
     */
    private static String extractRecordsetFragments(String html) {
        StringBuilder fragments = new StringBuilder();
        int pos = 0;
        while (pos < html.length()) {
            int record = html.indexOf("<record", pos);
            if (record < 0) {
                break;
            }
            int cdata = html.indexOf("<![CDATA[", record);
            if (cdata < 0 || cdata - record > 200) {
                pos = record + 7;
                continue;
            }
            int end = html.indexOf("]]>", cdata + 9);
            if (end < 0) {
                break;
            }
            if (fragments.length() > 0) {
                fragments.append('\n');
            }
            fragments.append(html, cdata + 9, end);
            pos = end + 3;
            if (fragments.length() > 200_000) {
                break;
            }
        }
        return fragments.toString();
    }

    private static List<ListItem> itemsFromJsonArray(JsonNode array, String baseUrl, int limit) {
        List<ListItem> items = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (JsonNode n : array) {
            if (!n.isObject()) {
                continue;
            }
            String title = firstNonBlank(
                    cleanTitle(n.path("title").asText(""), ""),
                    cleanTitle(n.path("FILENAME").asText(""), ""),
                    cleanTitle(n.path("showTitle").asText(""), ""),
                    cleanTitle(n.path("name").asText(""), ""));
            LocalDate date = extractDate(firstNonBlank(
                    n.path("pubDate").asText(""),
                    n.path("PUBDATE").asText(""),
                    n.path("publishTime").asText(""),
                    n.path("date").asText("")));
            String href = "";
            String urls = n.path("urls").asText("");
            if (!urls.isBlank()) {
                try {
                    href = JSON.readTree(urls).path("pc").asText("");
                } catch (Exception ignored) {
                    // urls 不是合法 JSON 字符串时回退其他字段
                }
            }
            href = firstNonBlank(href,
                    n.path("URL").asText(""),
                    n.path("url").asText(""),
                    n.path("link").asText(""),
                    n.path("relationUrl").asText(""));
            if (href.isBlank() || title.length() < 6 || isNavTitle(title)) {
                continue;
            }
            String resolved = stripFragment(resolveUrl(baseUrl, href));
            if (resolved == null || seen.contains(resolved)) {
                continue;
            }
            items.add(new ListItem(title, resolved, date));
            seen.add(resolved);
            if (items.size() >= limit) {
                break;
            }
        }
        return items;
    }

    private static String extractBalancedArray(String text, int openIndex) {
        if (openIndex < 0 || openIndex >= text.length() || text.charAt(openIndex) != '[') {
            return null;
        }
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = openIndex; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == '[') {
                depth++;
            } else if (c == ']') {
                depth--;
                if (depth == 0) {
                    return text.substring(openIndex, i + 1);
                }
            }
        }
        return null;
    }

    /**
     * 部分政府信息公开页地址带有 gk/cid 参数，列表不是 iframe 而是由 jQuery 的
     * $("#iframe").load(url) 异步装入 div；从页面锚点的 cid + data-url 还原真实栏目地址。
     */
    public String resolveDeferredListUrl(String html, String pageUrl) {
        if (html == null || html.isBlank() || pageUrl == null || pageUrl.isBlank()) {
            return null;
        }
        if (!IFRAME_CONTAINER.matcher(html).find() && !JQUERY_LOAD.matcher(html).find()) {
            return null;
        }
        String cid = queryParam(pageUrl, "cid");
        if (cid == null || cid.isBlank()) {
            return null;
        }
        for (AnchorSpan anchor : scanAnchors(html)) {
            Map<String, String> attrs = parseAttrs(anchor.attrsRaw());
            String anchorCid = attrs.get("cid");
            if (anchorCid == null || !anchorCid.trim().equals(cid.trim())) {
                continue;
            }
            String dataUrl = firstNonBlank(attrs.get("data-url"), attrs.get("href"));
            if (dataUrl == null || dataUrl.isBlank() || dataUrl.startsWith("#")) {
                continue;
            }
            String target = resolveUrl(pageUrl, HtmlUtils.htmlUnescape(dataUrl).trim());
            if (target != null && !target.equals(pageUrl)) {
                return target;
            }
        }
        return null;
    }

    private static String queryParam(String url, String name) {
        int q = url.indexOf('?');
        if (q < 0) {
            return null;
        }
        String query = url.substring(q + 1);
        int hash = query.indexOf('#');
        if (hash >= 0) {
            query = query.substring(0, hash);
        }
        for (String part : query.split("&")) {
            int eq = part.indexOf('=');
            if (eq > 0 && part.substring(0, eq).equalsIgnoreCase(name)) {
                try {
                    return URLDecoder.decode(part.substring(eq + 1), StandardCharsets.UTF_8);
                } catch (RuntimeException e) {
                    return part.substring(eq + 1);
                }
            }
        }
        return null;
    }

    public Detail parseDetail(String html, String fallbackTitle) {
        String page = html == null ? "" : html;
        Map<String, String> meta = metaMap(page);
        String fallback = fallbackTitle == null ? "" : fallbackTitle.trim();
        String metaTitle = usableDetailTitle(firstMeta(meta, "articletitle", "title", "contenttitle"), fallback);
        String h1Title = usableDetailTitle(extractH1Title(page), fallback);
        String htmlTitle = usableDetailTitle(extractHtmlTitle(page), fallback);
        String title = firstMeaningful(metaTitle, h1Title, htmlTitle, fallback);
        LocalDate publishDate = extractPublishDate(page, meta);
        String source = extractSource(page, meta);
        String content = extractContent(page);
        return new Detail(title, publishDate, source, content);
    }

    private static String usableDetailTitle(String raw, String fallback) {
        String title = cleanTitle(raw == null ? "" : raw, "");
        if (title.isEmpty()) {
            return "";
        }
        boolean columnTitle = (title.contains("通知公告") && title.contains("政务公开"))
                || title.matches("^通知公告\\s*[-_|｜].*")
                || (title.contains("政府信息公开") && title.contains("政务公开"));
        if (!fallback.isEmpty() && columnTitle && !fallback.contains("通知公告") && !fallback.contains("政府信息公开")) {
            return "";
        }
        return title;
    }

    private static String extractH1Title(String page) {
        String html = maskNonMarkup(page);
        String best = "";
        int bestScore = -1;
        int cursor = 0;
        while (cursor < html.length()) {
            int start = indexOfIgnoreCase(html, "<h", cursor, html.length());
            if (start < 0) {
                break;
            }
            int levelPos = start + 2;
            if (levelPos + 1 >= html.length()) {
                break;
            }
            char levelChar = html.charAt(levelPos);
            char boundary = html.charAt(levelPos + 1);
            if (levelChar < '1' || levelChar > '3'
                    || (!Character.isWhitespace(boundary) && boundary != '>' && boundary != '/')) {
                cursor = levelPos;
                continue;
            }
            int tagEnd = findTagEnd(html, levelPos + 1);
            if (tagEnd < 0) {
                break;
            }
            String closeTag = "</h" + levelChar;
            int close = indexOfIgnoreCase(html, closeTag, tagEnd + 1, html.length());
            if (close < 0) {
                cursor = tagEnd + 1;
                continue;
            }
            int closeEnd = html.indexOf('>', close + closeTag.length());
            if (closeEnd < 0) {
                break;
            }
            int level = levelChar - '0';
            String attrs = html.substring(levelPos + 1, tagEnd).toLowerCase(Locale.ROOT);
            String text = cleanTitle(cleanInline(html.substring(tagEnd + 1, close)), "");
            cursor = closeEnd + 1;
            if (text.length() < 2) {
                continue;
            }
            boolean titleAttr = attrs.contains("title") || attrs.contains("art") || attrs.contains("main");
            int score = text.length();
            if (level == 1) {
                score += 1000;
            } else if (titleAttr) {
                score += 800;
            } else {
                continue;
            }
            if (score > bestScore) {
                bestScore = score;
                best = text;
            }
        }
        return best;
    }

    private static String extractHtmlTitle(String page) {
        int start = findOpenTag(page, "<title", 0);
        if (start < 0) {
            return "";
        }
        int tagEnd = findTagEnd(page, start + 6);
        if (tagEnd < 0) {
            return "";
        }
        int close = indexOfIgnoreCase(page, "</title", tagEnd + 1, page.length());
        if (close < 0) {
            return "";
        }
        String raw = cleanInline(page.substring(tagEnd + 1, close));
        if (raw.isEmpty()) {
            return "";
        }
        String[] parts = raw.split("\\s*[_|]\\s*|\\s+-\\s+|\\s+—\\s+");
        String best = "";
        for (String part : parts) {
            String p = part.trim();
            if (p.length() >= 6 && p.length() > best.length()) {
                best = p;
            }
        }
        return best.isEmpty() ? raw : best;
    }

    private static String extractSource(String page, Map<String, String> meta) {
        String fromMeta = firstMeta(meta, "contentsource", "source", "articlesource", "sourceunit");
        if (!fromMeta.isBlank()) {
            return cleanSource(fromMeta);
        }
        Matcher m = SOURCE_LABEL.matcher(page);
        while (m.find()) {
            int pos = skipTagsAndWhitespace(page, m.end());
            if (pos >= page.length()) {
                break;
            }
            int end = pos;
            while (end < page.length() && end - pos < 60) {
                char c = page.charAt(end);
                if (c == '<' || c == '|' || Character.isWhitespace(c)) {
                    break;
                }
                end++;
            }
            if (end - pos >= 2) {
                return cleanSource(page.substring(pos, end));
            }
        }
        return "";
    }

    private static int skipTagsAndWhitespace(String page, int from) {
        int i = from;
        while (i < page.length()) {
            char c = page.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            if (c == '<') {
                int gt = page.indexOf('>', i + 1);
                if (gt <= i + 1) {
                    break;
                }
                i = gt + 1;
                continue;
            }
            break;
        }
        return i;
    }

    private static String cleanSource(String raw) {
        String s = cleanInline(raw);
        s = s.replaceAll("[\\s\\u3000]+", " ").trim();
        s = s.replaceAll("^(?:来源|信息来源|来源单位)\\s*[：:]?\\s*", "").trim();
        String lower = s.toLowerCase(Locale.ROOT);
        if (s.contains("'+") || s.contains("+'") || s.contains("${") || s.contains("{{")
                || s.contains("document.") || lower.contains("docsource")) {
            return "";
        }
        if (s.length() < 2 || s.matches("^[：:\\-—\\s]+$")) {
            return "";
        }
        for (String noise : List.of("分享", "扫一扫", "打印本页", "关闭窗口", "字体", "字号", "【", "】")) {
            if (s.startsWith(noise) || s.equals(noise)) {
                return "";
            }
        }
        if (s.contains("分享到") || s.contains("责任编辑：") || s.contains("<")) {
            return "";
        }
        if (s.length() > 60) {
            s = s.substring(0, 60);
        }
        return s;
    }

    private static LocalDate extractLabeledDate(String page, Pattern labelPattern) {
        Matcher m = labelPattern.matcher(page);
        while (m.find()) {
            int pos = m.end();
            while (pos < page.length() && Character.isWhitespace(page.charAt(pos))) {
                pos++;
            }
            if (pos < page.length() && (page.charAt(pos) == '：' || page.charAt(pos) == ':')) {
                pos++;
            }
            pos = skipTagsAndWhitespace(page, pos);
            if (pos >= page.length()) {
                continue;
            }
            Matcher dm = DATE_TEXT.matcher(page);
            dm.region(pos, page.length());
            if (dm.lookingAt()) {
                LocalDate d = safeDate(dm.group(1), dm.group(2), dm.group(3));
                if (d != null) {
                    return d;
                }
            }
        }
        return null;
    }

    private static LocalDate extractPublishDate(String page, Map<String, String> meta) {
        String metaDate = firstMeta(meta, "pubdate", "publishdate", "articlepubdate", "firstpublishedtime",
                "contentdate", "publish_time", "publishtime", "date");
        LocalDate d = extractDate(metaDate);
        if (d != null) {
            return d;
        }
        d = extractLabeledDate(page, PUBLISH_DATE_LABEL);
        if (d == null) {
            d = extractLabeledDate(page, ISSUE_DATE_LABEL);
        }
        if (d != null) {
            return d;
        }
        d = dateFromUrlFromLifecycle(page);
        if (d != null) {
            return d;
        }
        String bodyOnly = page;
        int headStart = findOpenTag(page, "<head", 0);
        if (headStart >= 0) {
            int headClose = indexOfIgnoreCase(page, "</head", headStart + 5, page.length());
            if (headClose >= 0) {
                int headCloseEnd = page.indexOf('>', headClose + 6);
                if (headCloseEnd >= 0) {
                    bodyOnly = page.substring(headCloseEnd + 1);
                }
            }
        }
        String text = MostNoticeCrawler.htmlToText(stripClockWidgets(bodyOnly));
        Matcher m = DATE_TEXT.matcher(text);
        while (m.find()) {
            d = safeDate(m.group(1), m.group(2), m.group(3));
            if (d != null && d.getYear() >= 2000 && d.getYear() <= LocalDate.now().getYear() + 1) {
                return d;
            }
        }
        return null;
    }

    /** 去掉模板里的当前时间/时钟挂件，避免把隐藏的旧日期当成发布日期。 */
    private static String stripClockWidgets(String html) {
        String lower = html.toLowerCase(Locale.ROOT);
        if (!lower.contains("current-time") && !lower.contains("currenttime")) {
            return html;
        }
        StringBuilder out = new StringBuilder(html.length());
        int pos = 0;
        while (pos < html.length()) {
            int idx = lower.indexOf("current-time", pos);
            int alt = lower.indexOf("currenttime", pos);
            if (idx < 0 || (alt >= 0 && alt < idx)) {
                idx = alt;
            }
            if (idx < 0) {
                out.append(html, pos, html.length());
                break;
            }
            int open = lower.lastIndexOf('<', idx);
            if (open < pos) {
                out.append(html, pos, idx + 12);
                pos = idx + 12;
                continue;
            }
            int openEnd = lower.indexOf('>', idx);
            if (openEnd < 0) {
                out.append(html, pos, html.length());
                break;
            }
            char first = lower.charAt(open + 1);
            int nameEnd = open + 1;
            while (nameEnd < openEnd && Character.isLetterOrDigit(lower.charAt(nameEnd))) {
                nameEnd++;
            }
            String tag = first == '/' || nameEnd == open + 1 ? "" : lower.substring(open + 1, nameEnd);
            out.append(html, pos, open);
            if (tag.isEmpty()) {
                pos = idx + 12;
                continue;
            }
            int close = lower.indexOf("</" + tag, openEnd + 1);
            if (close < 0) {
                pos = openEnd + 1;
                continue;
            }
            int closeEnd = lower.indexOf('>', close + 2 + tag.length());
            pos = closeEnd < 0 ? html.length() : closeEnd + 1;
        }
        return out.toString();
    }

    private static String extractContent(String page) {
        String cleaned = maskNonMarkup(page);
        for (String token : SPECIFIC_CONTENT_TOKENS) {
            String best = bestByToken(cleaned, token, 40);
            if (!best.isEmpty()) {
                return best;
            }
        }
        String paragraphs = extractParagraphs(cleaned);
        if (paragraphs.length() >= 100) {
            return truncate(paragraphs);
        }
        for (String token : GENERIC_CONTENT_TOKENS) {
            String best = bestByToken(cleaned, token, 120);
            if (!best.isEmpty()) {
                return best;
            }
        }
        String largest = largestBlock(cleaned);
        if (!largest.isEmpty()) {
            return largest;
        }
        if (paragraphs.length() >= 40) {
            return truncate(paragraphs);
        }
        return truncate(cleanArticleText(MostNoticeCrawler.htmlToText(cleaned)));
    }

    private static String bestByToken(String html, String token, int minLength) {
        Pattern open = Pattern.compile(
                "<(div|article|section|td)\\b[^>]*(?:class|id)\\s*=\\s*(?:\"[^\"]*" + Pattern.quote(token)
                        + "[^\"]*\"|'[^']*" + Pattern.quote(token) + "[^']*')[^>]*>",
                Pattern.CASE_INSENSITIVE);
        Matcher m = open.matcher(html);
        String best = "";
        int checked = 0;
        while (m.find() && checked < 6) {
            checked++;
            String tag = m.group(1);
            String inner = balancedInner(html, m.start(), m.end(), tag);
            String text = cleanArticleText(MostNoticeCrawler.htmlToText(inner));
            if (text.length() > best.length()) {
                best = text;
            }
        }
        if (best.length() >= minLength) {
            return truncate(best);
        }
        return "";
    }

    private static String extractParagraphs(String html) {
        List<String> lines = new ArrayList<>();
        int total = 0;
        int cursor = 0;
        int scanned = 0;
        while (total < 40000 && scanned < 600) {
            int open = findOpenTag(html, "<p", cursor);
            if (open < 0) {
                break;
            }
            int tagEnd = findTagEnd(html, open + 2);
            if (tagEnd < 0) {
                break;
            }
            int close = indexOfIgnoreCase(html, "</p", tagEnd + 1, html.length());
            if (close < 0) {
                break;
            }
            int closeEnd = html.indexOf('>', close + 2);
            if (closeEnd < 0) {
                break;
            }
            cursor = closeEnd + 1;
            scanned++;
            String text = cleanInline(html.substring(tagEnd + 1, close));
            if (text.length() < 4 || isBoilerplateLine(text)) {
                continue;
            }
            lines.add(text);
            total += text.length();
        }
        return String.join("\n", lines);
    }

    private static String largestBlock(String html) {
        Pattern open = Pattern.compile(
                "<(div|article|section|td)\\b[^>]*(?:class|id)\\s*=\\s*(?:\"[^\"]+\"|'[^']+')[^>]*>",
                Pattern.CASE_INSENSITIVE);
        Matcher m = open.matcher(html);
        String best = "";
        int checked = 0;
        while (m.find() && checked < 160) {
            checked++;
            String inner = balancedInner(html, m.start(), m.end(), m.group(1));
            if (inner.length() < 80) {
                continue;
            }
            String text = cleanArticleText(MostNoticeCrawler.htmlToText(inner));
            if (text.length() > best.length()) {
                best = text;
            }
        }
        return best.length() >= 100 ? truncate(best) : "";
    }

    private static String balancedInner(String html, int openStart, int contentStart, String tag) {
        String lowerTag = tag.toLowerCase(Locale.ROOT);
        Pattern tagPattern = Pattern.compile("</?" + lowerTag + "\\b[^>]*>", Pattern.CASE_INSENSITIVE);
        Matcher m = tagPattern.matcher(html);
        m.region(contentStart, html.length());
        int depth = 1;
        while (m.find()) {
            String token = m.group();
            if (token.startsWith("</")) {
                depth--;
                if (depth == 0) {
                    return html.substring(contentStart, m.start());
                }
            } else if (!token.endsWith("/>")) {
                depth++;
            }
        }
        int end = html.length();
        for (String marker : List.of("<style", "<script", "<div id=\"jianrong\"", "<div class=\"layout_footer")) {
            int pos = html.indexOf(marker, contentStart);
            if (pos >= 0 && pos < end) {
                end = pos;
            }
        }
        return html.substring(contentStart, Math.max(contentStart, end));
    }

    private static String cleanArticleText(String text) {
        if (text == null || text.isBlank()) {
            return "";
        }
        List<String> lines = new ArrayList<>();
        for (String raw : text.split("\n")) {
            String line = INLINE_SPACE.matcher(raw).replaceAll(" ").trim();
            if (line.isEmpty() || isBoilerplateLine(line)) {
                continue;
            }
            if (line.length() <= 8 && (line.equals("大 中 小") || line.matches("^[\\[【(（]?[-—_\\d\\s]+[\\]】)）]?$"))) {
                continue;
            }
            lines.add(line);
        }
        return String.join("\n", lines);
    }

    private static boolean isBoilerplateLine(String line) {
        if (line == null || line.isEmpty()) {
            return true;
        }
        if (line.length() <= 40) {
            for (String prefix : BOILERPLATE_PREFIXES) {
                if (line.startsWith(prefix)) {
                    return true;
                }
            }
            if (line.matches("^[\\[【(（].{0,20}(打印|关闭|分享|字体|收藏).{0,20}[\\]】)）]$")) {
                return true;
            }
        }
        return false;
    }

    private static String truncate(String text) {
        return text.length() <= 60000 ? text : text.substring(0, 60000);
    }

    private static LocalDate dateFromUrlFromLifecycle(String page) {
        Matcher m = Pattern.compile("(?:Canonical|canonical|url|URL|location)\\s*=\\s*[\"']([^\"']+)[\"']")
                .matcher(page.length() > 6000 ? page.substring(0, 6000) : page);
        while (m.find()) {
            LocalDate d = dateFromUrl(m.group(1));
            if (d != null) {
                return d;
            }
        }
        return null;
    }

    public static LocalDate extractDate(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        Matcher m = DATE_TEXT.matcher(raw);
        while (m.find()) {
            LocalDate date = safeDate(m.group(1), m.group(2), m.group(3));
            if (date != null) {
                return date;
            }
        }
        return null;
    }

    public static LocalDate dateFromUrl(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        int q = url.indexOf('?');
        String path = q >= 0 ? url.substring(0, q) : url;
        for (Pattern p : List.of(URL_DATE_YMD, URL_DATE_SLASH, URL_DATE_DASH)) {
            Matcher m = p.matcher(path);
            while (m.find()) {
                LocalDate d = safeDate(m.group(1), m.group(2), m.group(3));
                if (d != null && d.getYear() >= 2015 && d.getYear() <= LocalDate.now().getYear() + 1) {
                    return d;
                }
            }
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

    private static boolean isExternalArticleLikeUrl(String url) {
        try {
            URI u = URI.create(url);
            String path = u.getPath() == null ? "" : u.getPath();
            return !path.isEmpty() && !path.endsWith("/");
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static boolean isArticleLikeUrl(String url, String baseUrl) {
        URI u;
        URI base;
        try {
            u = URI.create(url);
            base = URI.create(baseUrl);
        } catch (RuntimeException e) {
            return false;
        }
        String path = u.getPath() == null ? "" : u.getPath();
        String lower = path.toLowerCase(Locale.ROOT);
        if (lower.isEmpty() || lower.endsWith("/") || lower.equals("/")) {
            return false;
        }
        String basePath = base.getPath() == null ? "" : base.getPath().toLowerCase(Locale.ROOT);
        if (lower.equals(basePath)) {
            return false;
        }
        String filename = lower.substring(lower.lastIndexOf('/') + 1);
        boolean dateInPath = dateFromUrl(url) != null;
        boolean hanwebArt = lower.matches(".*/art/\\d{4}/art_[0-9a-z]+\\.(?:shtml|html?)$");
        boolean numericArticleDir = false;
        String[] segments = path.split("/");
        for (int i = 0; i < segments.length - 1; i++) {
            if (segments[i].matches("20\\d{2}\\d{4,}")) {
                numericArticleDir = true;
                break;
            }
        }
        if (filename.matches("^(index|list|default|main|more|search|home|map|sitemap|rss|login|register)"
                + "[._-]?.*\\.(html?|shtml|jsp|aspx|php)$")
                && !(dateInPath || numericArticleDir || hanwebArt)) {
            return false;
        }
        if (lower.matches(".*/(page|index|list|default)[_-]?\\d+\\.(html?|shtml|jsp|aspx|php)$")) {
            return false;
        }
        String query = u.getQuery() == null ? "" : u.getQuery().toLowerCase(Locale.ROOT);
        if (query.matches("(?:^|&)(page|pageno|pagenum|pageindex|p|page_id)=\\d+.*")) {
            return false;
        }
        boolean strongKeyword = filename.matches(
                ".*(content|detail|article|info|show|view|post|doc|notice|tzgg|gonggao|gongshi).*");
        boolean numericId = NUMERIC_ID.matcher(filename).matches();
        return dateInPath || strongKeyword || numericId || hanwebArt;
    }

    private static String chooseTitle(String anchorText, String titleAttr) {
        String t1 = cleanTitle(anchorText, "");
        String t2 = cleanTitle(titleAttr, "");
        if (t1.length() < 6) {
            return t2;
        }
        if (t2.length() < 6) {
            return t1;
        }
        if (t1.length() > Math.max(t2.length() * 2, t2.length() + 40)) {
            return t2;
        }
        return t2.length() > t1.length() ? t2 : t1;
    }

    private static String cleanTitle(String raw, String fallback) {
        String text = raw == null ? "" : raw.trim();
        if (text.isEmpty()) {
            return fallback == null ? "" : fallback.trim();
        }
        text = DATE_TEXT.matcher(text).replaceAll(" ");
        text = text.replaceAll("[\\s\\u3000]*[\\[【(（]\\s*[\\]】)）][\\s\\u3000]*", " ");
        text = text.replaceAll("^[\\s·•\\-—>»»\\|]+", "").replaceAll("[\\s·•\\-—<«\\|]+$", "");
        text = ANY_SPACE.matcher(text).replaceAll(" ").trim();
        if (text.length() > 500) {
            text = text.substring(0, 500);
        }
        return text;
    }

    private static boolean isNavTitle(String title) {
        if (title == null || title.isBlank()) {
            return true;
        }
        String t = title.trim();
        if (t.length() < 6) {
            return true;
        }
        if (NAV_TITLES.contains(t)) {
            return true;
        }
        return t.matches("^[\\d\\s\\p{Punct}·•]+$");
    }

    private static boolean inListItemContext(String html, int anchorStart) {
        String prefix = html.substring(Math.max(0, anchorStart - 500), anchorStart).toLowerCase(Locale.ROOT);
        int lastOpenLi = Math.max(prefix.lastIndexOf("<li"), prefix.lastIndexOf("<tr"));
        lastOpenLi = Math.max(lastOpenLi, Math.max(prefix.lastIndexOf("<dd"), prefix.lastIndexOf("<article")));
        if (lastOpenLi < 0) {
            return false;
        }
        int closeTag = prefix.lastIndexOf("</li>");
        closeTag = Math.max(closeTag, prefix.lastIndexOf("</tr>"));
        closeTag = Math.max(closeTag, Math.max(prefix.lastIndexOf("</dd>"), prefix.lastIndexOf("</article>")));
        return lastOpenLi > closeTag;
    }

    private static String snippetAfter(String html, int from, int maxLength) {
        if (from >= html.length()) {
            return "";
        }
        String snippet = html.substring(from, Math.min(html.length(), from + maxLength));
        int cutoff = snippet.length();
        for (String marker : List.of("</li>", "</tr>", "</dd>", "</dl>", "</ul>")) {
            int pos = snippet.toLowerCase(Locale.ROOT).indexOf(marker);
            if (pos >= 0 && pos < cutoff) {
                cutoff = pos;
            }
        }
        return cleanInline(snippet.substring(0, cutoff));
    }

    private static String snippetBefore(String html, int from, int maxLength) {
        String snippet = html.substring(Math.max(0, from - maxLength), from);
        int keepFrom = 0;
        for (String marker : List.of("<li", "<tr", "<dd", "</tr>", "</li>", "</dd>")) {
            int pos = snippet.toLowerCase(Locale.ROOT).lastIndexOf(marker);
            if (pos >= 0) {
                keepFrom = Math.max(keepFrom, pos + marker.length());
            }
        }
        return cleanInline(snippet.substring(Math.min(keepFrom, snippet.length())));
    }

    private static Map<String, String> metaMap(String page) {
        Map<String, String> map = new HashMap<>();
        Matcher m = META_TAG.matcher(page);
        int checked = 0;
        while (m.find() && checked < 80) {
            checked++;
            Map<String, String> attrs = parseAttrs(m.group(1));
            String content = attrs.get("content");
            if (content == null || content.isBlank()) {
                continue;
            }
            String key = attrs.getOrDefault("name", attrs.getOrDefault("property", ""));
            if (!key.isBlank()) {
                map.putIfAbsent(key.trim().toLowerCase(Locale.ROOT), HtmlUtils.htmlUnescape(content).trim());
            }
        }
        return map;
    }

    private static String firstMeta(Map<String, String> meta, String... keys) {
        for (String key : keys) {
            String v = meta.get(key);
            if (v != null && !v.isBlank()) {
                return v;
            }
        }
        return "";
    }

    private static Map<String, String> parseAttrs(String attrText) {
        Map<String, String> map = new HashMap<>();
        Matcher m = ELEMENT_ATTR.matcher(attrText == null ? "" : attrText);
        while (m.find()) {
            String name = m.group(1).toLowerCase(Locale.ROOT);
            String value = firstNonBlank(m.group(2), m.group(3), m.group(4));
            map.putIfAbsent(name, value);
        }
        return map;
    }

    private static String matchAttr(Pattern pattern, String attrs) {
        Matcher m = pattern.matcher(attrs == null ? "" : attrs);
        if (m.find()) {
            for (int i = 1; i <= m.groupCount(); i++) {
                String value = m.group(i);
                if (value != null && !value.isBlank()) {
                    return value;
                }
            }
        }
        return "";
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v;
            }
        }
        return "";
    }

    private static String firstMeaningful(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return "";
    }

    public static String resolveUrl(String baseUrl, String href) {
        if (href == null || href.isBlank()) {
            return null;
        }
        String h = href.trim().replace(" ", "%20");
        try {
            if (h.startsWith("//")) {
                URI baseUri = URI.create(baseUrl);
                h = (baseUri.getScheme() == null ? "https" : baseUri.getScheme()) + ":" + h;
            }
            URI base = URI.create(baseUrl);
            URI resolved = base.resolve(h).normalize();
            String scheme = resolved.getScheme();
            if (scheme == null || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https"))) {
                return null;
            }
            String s = resolved.toString();
            return s.length() > 760 ? s.substring(0, 760) : s;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String stripFragment(String url) {
        if (url == null) {
            return null;
        }
        int hash = url.indexOf('#');
        return hash >= 0 ? url.substring(0, hash) : url;
    }

    public static boolean isExternal(String listUrl, String targetUrl) {
        try {
            String h1 = URI.create(listUrl).getHost();
            String h2 = URI.create(targetUrl).getHost();
            if (h1 == null || h2 == null) {
                return true;
            }
            return !stripWww(h1).equalsIgnoreCase(stripWww(h2));
        } catch (RuntimeException e) {
            return true;
        }
    }

    private static String stripWww(String host) {
        String h = host.toLowerCase(Locale.ROOT);
        return h.startsWith("www.") ? h.substring(4) : h;
    }

    private static String cleanInline(String raw) {
        if (raw == null) {
            return "";
        }
        String text = HtmlUtils.htmlUnescape(TAG.matcher(raw).replaceAll(" "));
        return ANY_SPACE.matcher(text).replaceAll(" ").trim();
    }
}
