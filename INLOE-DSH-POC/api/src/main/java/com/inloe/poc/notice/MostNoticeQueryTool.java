package com.inloe.poc.notice;

import com.inloe.poc.bid.BidConstants;
import com.inloe.poc.bid.tools.BidTool;
import com.inloe.poc.bid.tools.BidToolContext;
import com.inloe.poc.bid.tools.BidToolException;
import com.inloe.poc.bid.tools.BidToolLevel;
import com.inloe.poc.bid.tools.BidToolParam;
import com.inloe.poc.bid.tools.BidToolSpec;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

/**
 * 科技部通知公告检索（T1 只读）：供“科技部通知公告助手”数字员工查询公开公示数据
 * （inloe_notice_article 中 site_key=most_kjjh 的站点文章，来源为国家科技管理信息系统公共服务平台 通知公告 栏目）。
 */
@Component
public class MostNoticeQueryTool implements BidTool {

    public static final String NAME = "inloe_most_notice_query";
    public static final String UNAVAILABLE_CODE = "MOST_NOTICE_UNAVAILABLE";
    public static final String NOT_FOUND_CODE = "MOST_NOTICE_NOT_FOUND";
    private static final int MAX_CONTENT_CHARS = 6000;
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final MostNoticeRepository repository;
    private final BidToolSpec spec;

    public MostNoticeQueryTool(MostNoticeRepository repository) {
        this.repository = repository;
        this.spec = new BidToolSpec(NAME, "科技部通知公告检索", BidToolLevel.T1,
                "检索公开公示数据中已抓取入库的国家科技部通知公告（标题、发布日期、来源、正文摘要/全文、原文链接）。"
                        + "可按关键词、来源单位、发布日期范围筛选，按发布日期倒序返回；传 id 时返回单条公告全文。"
                        + "数据来自公开公示科技部通知公告通道（most_kjjh），仅供只读查询。",
                List.of(
                        BidToolParam.integer("id", false, "公告 ID（传入时返回该条公告全文，忽略其他筛选条件）"),
                        BidToolParam.string("keyword", false, "关键词，匹配标题、来源或正文（模糊匹配）"),
                        BidToolParam.string("source", false, "来源单位关键词（模糊匹配，如“科技部”“自然科学基金委”）"),
                        BidToolParam.string("dateFrom", false, "发布日期下限，格式 YYYY-MM-DD（含）"),
                        BidToolParam.string("dateTo", false, "发布日期上限，格式 YYYY-MM-DD（含）"),
                        BidToolParam.integer("limit", false, "返回条数，默认 10，上限 50"),
                        BidToolParam.integer("offset", false, "偏移量，默认 0，用于翻页"),
                        BidToolParam.bool("includeContent", false, "是否返回正文全文（默认 false，仅返回摘要）")));
    }

    @Override
    public BidToolSpec spec() {
        return spec;
    }

    @Override
    public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
        Map<String, Object> input = params == null ? Map.of() : params;
        try {
            Object idValue = input.get("id");
            if (idValue instanceof Number number) {
                return byId(number.longValue());
            }
            String keyword = trimToNull(input.get("keyword"));
            String source = trimToNull(input.get("source"));
            LocalDate dateFrom = parseDate(input.get("dateFrom"), "dateFrom");
            LocalDate dateTo = parseDate(input.get("dateTo"), "dateTo");
            if (dateFrom != null && dateTo != null && dateFrom.isAfter(dateTo)) {
                throw BidToolException.badParam("dateFrom 不能晚于 dateTo");
            }
            int limit = clamp(input.get("limit"), 10, 1, 50);
            int offset = clamp(input.get("offset"), 0, 0, 10000);
            boolean includeContent = Boolean.TRUE.equals(input.get("includeContent"));

            MostNoticeRepository.SearchResult found = repository.search(keyword, source, dateFrom, dateTo, limit, offset);
            List<Map<String, Object>> rows = new ArrayList<>();
            for (MostNoticeRepository.NoticeSummary item : found.items()) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("id", item.id());
                row.put("title", item.title());
                row.put("url", item.url());
                row.put("publishDate", item.publishDate() == null ? null : item.publishDate().toString());
                row.put("source", item.source());
                row.put("excerpt", item.excerpt());
                row.put("external", item.external());
                row.put("contentLength", item.contentLength());
                if (includeContent && !item.external()) {
                    Optional<MostNoticeRepository.NoticeDetail> detail = repository.findById(item.id());
                    detail.ifPresent(d -> row.put("content", truncate(d.content(), MAX_CONTENT_CHARS)));
                }
                row.put("lastCrawledAt", format(item.lastCrawledAt()));
                rows.add(row);
            }

            Map<String, Object> result = baseResult();
            result.put("total", found.total());
            result.put("returned", rows.size());
            result.put("offset", offset);
            result.put("limit", limit);
            result.put("rows", rows);
            putStatsAndSchedule(result);
            result.put("note", found.total() > rows.size()
                    ? "共命中 " + found.total() + " 条，本次返回 " + rows.size() + " 条；可调大 limit（上限 50）或调整 offset 翻页。"
                    : "以上为公开公示数据中符合条件的科技部通知公告最新记录（按发布日期倒序）。");
            return result;
        } catch (DataAccessException e) {
            throw unavailable();
        }
    }

    private Map<String, Object> byId(long id) {
        MostNoticeRepository.NoticeDetail detail = repository.findById(id)
                .orElseThrow(() -> new BidToolException(404, NOT_FOUND_CODE, "通知公告不存在：id=" + id));
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", detail.id());
        row.put("title", detail.title());
        row.put("url", detail.url());
        row.put("publishDate", detail.publishDate() == null ? null : detail.publishDate().toString());
        row.put("source", detail.source());
        row.put("external", detail.external());
        row.put("contentLength", detail.contentLength());
        boolean truncated = detail.contentLength() > MAX_CONTENT_CHARS;
        row.put("content", truncate(detail.content(), MAX_CONTENT_CHARS));
        row.put("contentTruncated", truncated);
        row.put("lastCrawledAt", format(detail.lastCrawledAt()));

        Map<String, Object> result = baseResult();
        result.put("total", 1);
        result.put("returned", 1);
        result.put("rows", List.of(row));
        putStatsAndSchedule(result);
        result.put("note", detail.external()
                ? "该条为外部链接，仅收录列表元信息，正文未抓取。"
                : "以上为公告全文" + (truncated ? "（已截断至 " + MAX_CONTENT_CHARS + " 字）" : "") + "。");
        return result;
    }

    private Map<String, Object> baseResult() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schemaVersion", BidConstants.SCHEMA_VERSION);
        result.put("dataset", "inloe_notice_article");
        result.put("dataSource", "国家科技管理信息系统公共服务平台（科技部）通知公告（公开公示 most_kjjh 通道）");
        result.put("dataSourceUrl", "https://service.most.gov.cn/kjjh_tztg/");
        return result;
    }

    private void putStatsAndSchedule(Map<String, Object> result) {
        MostNoticeRepository.Stats stats = repository.stats();
        Map<String, Object> statMap = new LinkedHashMap<>();
        statMap.put("totalAll", stats.total());
        statMap.put("externalCount", stats.externalCount());
        statMap.put("earliestPublishDate", stats.earliestPublishDate() == null ? null : stats.earliestPublishDate().toString());
        statMap.put("latestPublishDate", stats.latestPublishDate() == null ? null : stats.latestPublishDate().toString());
        statMap.put("lastCrawledAt", format(stats.lastCrawledAt()));
        result.put("stats", statMap);
        repository.findSchedule().ifPresent(schedule -> {
            Map<String, Object> scheduleMap = new LinkedHashMap<>();
            scheduleMap.put("enabled", schedule.enabled());
            scheduleMap.put("cron", schedule.cronExpression());
            scheduleMap.put("nextRunAt", format(schedule.nextRunAt()));
            result.put("schedule", scheduleMap);
        });
    }

    private static BidToolException unavailable() {
        return new BidToolException(503, UNAVAILABLE_CODE,
                "公开公示科技部通知公告数据（most_kjjh）尚未初始化或暂不可用，请管理员检查公开公示数据表与爬取状态");
    }

    private static LocalDate parseDate(Object value, String field) {
        String raw = trimToNull(value);
        if (raw == null) {
            return null;
        }
        LocalDate date = MostNoticeCrawler.parseDate(raw);
        if (date == null) {
            throw BidToolException.badParam(field + " 应为 YYYY-MM-DD 格式的日期：" + raw);
        }
        return date;
    }

    private static String trimToNull(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    private static int clamp(Object value, int fallback, int min, int max) {
        int n = value instanceof Number number ? number.intValue() : fallback;
        return Math.max(min, Math.min(max, n));
    }

    private static String truncate(String text, int max) {
        if (text == null) {
            return "";
        }
        return text.length() <= max ? text : text.substring(0, max);
    }

    private static String format(LocalDateTime time) {
        return time == null ? null : TS.format(time);
    }
}
