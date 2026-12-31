package com.inloe.poc.notice;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 文章地区标识解析：优先沿用站点目录（inloe_notice_site.region）中的地区，
 * 站点未配置地区时再根据链接域名/目录中的省份或城市标识兜底推断。
 */
public final class NoticeRegionResolver {

    public static final String UNKNOWN = "未知";

    private static final Pattern HOST_TOKEN = Pattern.compile("(^|[.-])([a-z]+)(?=[.-]|$)");

    private static final Map<String, String> HOST_TOKENS = new LinkedHashMap<>();
    private static final Map<String, String> NAME_KEYWORDS = new LinkedHashMap<>();

    static {
        token("beijing", "北京市");
        token("bj", "北京市");
        token("tianjin", "天津市");
        token("tj", "天津市");
        token("hebei", "河北省");
        token("he", "河北省");
        token("shanxi", "山西省");
        token("sx", "山西省");
        token("neimenggu", "内蒙古自治区");
        token("nmg", "内蒙古自治区");
        token("liaoning", "辽宁省");
        token("ln", "辽宁省");
        token("jilin", "吉林省");
        token("jl", "吉林省");
        token("heilongjiang", "黑龙江省");
        token("hlj", "黑龙江省");
        token("shanghai", "上海市");
        token("sh", "上海市");
        token("jiangsu", "江苏省");
        token("js", "江苏省");
        token("zhejiang", "浙江省");
        token("zj", "浙江省");
        token("anhui", "安徽省");
        token("ah", "安徽省");
        token("fujian", "福建省");
        token("fj", "福建省");
        token("jiangxi", "江西省");
        token("jx", "江西省");
        token("shandong", "山东省");
        token("sd", "山东省");
        token("henan", "河南省");
        token("ha", "河南省");
        token("hubei", "湖北省");
        token("hb", "湖北省");
        token("hunan", "湖南省");
        token("hn", "湖南省");
        token("guangdong", "广东省");
        token("gd", "广东省");
        token("guangxi", "广西壮族自治区");
        token("gx", "广西壮族自治区");
        token("hainan", "海南省");
        token("hi", "海南省");
        token("chongqing", "重庆市");
        token("cq", "重庆市");
        token("sichuan", "四川省");
        token("sc", "四川省");
        token("guizhou", "贵州省");
        token("yunnan", "云南省");
        token("yn", "云南省");
        token("xizang", "西藏自治区");
        token("tibet", "西藏自治区");
        token("xz", "西藏自治区");
        token("shaanxi", "陕西省");
        token("sn", "陕西省");
        token("gansu", "甘肃省");
        token("gs", "甘肃省");
        token("qinghai", "青海省");
        token("qh", "青海省");
        token("ningxia", "宁夏回族自治区");
        token("nx", "宁夏回族自治区");
        token("xinjiang", "新疆维吾尔自治区");
        token("xj", "新疆维吾尔自治区");
        token("shenzhen", "深圳市");
        token("sz", "深圳市");
        token("guangzhou", "广州市");
        token("gz", "广州市");
        token("hangzhou", "杭州市");
        token("hz", "杭州市");
        token("nanjing", "南京市");
        token("nj", "南京市");
        token("suzhou", "苏州市");
        token("chengdu", "成都市");
        token("cd", "成都市");
        token("wuhan", "武汉市");
        token("wh", "武汉市");
        token("xian", "西安市");
        token("xa", "西安市");
        token("qingdao", "青岛市");
        token("qd", "青岛市");
        token("ningbo", "宁波市");
        token("nb", "宁波市");
        token("xiamen", "厦门市");
        token("xm", "厦门市");
        token("dalian", "大连市");
        token("dl", "大连市");

        keyword("北京", "北京市");
        keyword("天津", "天津市");
        keyword("河北", "河北省");
        keyword("山西", "山西省");
        keyword("内蒙古", "内蒙古自治区");
        keyword("辽宁", "辽宁省");
        keyword("吉林", "吉林省");
        keyword("黑龙江", "黑龙江省");
        keyword("上海", "上海市");
        keyword("江苏", "江苏省");
        keyword("浙江", "浙江省");
        keyword("安徽", "安徽省");
        keyword("福建", "福建省");
        keyword("江西", "江西省");
        keyword("山东", "山东省");
        keyword("河南", "河南省");
        keyword("湖北", "湖北省");
        keyword("湖南", "湖南省");
        keyword("广东", "广东省");
        keyword("广西", "广西壮族自治区");
        keyword("海南", "海南省");
        keyword("重庆", "重庆市");
        keyword("四川", "四川省");
        keyword("贵州", "贵州省");
        keyword("云南", "云南省");
        keyword("西藏", "西藏自治区");
        keyword("陕西", "陕西省");
        keyword("甘肃", "甘肃省");
        keyword("青海", "青海省");
        keyword("宁夏", "宁夏回族自治区");
        keyword("新疆", "新疆维吾尔自治区");
        keyword("深圳", "深圳市");
        keyword("广州", "广州市");
        keyword("杭州", "杭州市");
        keyword("南京", "南京市");
        keyword("苏州", "苏州市");
        keyword("成都", "成都市");
        keyword("武汉", "武汉市");
        keyword("西安", "西安市");
        keyword("青岛", "青岛市");
        keyword("宁波", "宁波市");
        keyword("厦门", "厦门市");
        keyword("大连", "大连市");
    }

    private NoticeRegionResolver() {
    }

    private static void token(String token, String region) {
        HOST_TOKENS.put(token, region);
    }

    private static void keyword(String keyword, String region) {
        NAME_KEYWORDS.put(keyword, region);
    }

    public static String resolve(String siteRegion, String url) {
        String region = normalize(siteRegion);
        if (!region.isEmpty()) {
            return region;
        }
        return inferFromUrl(url);
    }

    static String inferFromUrl(String url) {
        if (url == null || url.isBlank()) {
            return UNKNOWN;
        }
        String decoded = url;
        try {
            decoded = URLDecoder.decode(url, StandardCharsets.UTF_8);
        } catch (RuntimeException ignored) {
            // 保留原始链接继续按域名识别
        }
        for (Map.Entry<String, String> entry : NAME_KEYWORDS.entrySet()) {
            if (decoded.contains(entry.getKey())) {
                return entry.getValue();
            }
        }
        String host = null;
        try {
            host = URI.create(url.trim()).getHost();
        } catch (RuntimeException ignored) {
            // 非法链接按未知地区处理
        }
        if (host == null || host.isBlank()) {
            return UNKNOWN;
        }
        Matcher matcher = HOST_TOKEN.matcher(host.toLowerCase());
        while (matcher.find()) {
            String region = HOST_TOKENS.get(matcher.group(2));
            if (region != null) {
                return region;
            }
        }
        return UNKNOWN;
    }

    private static String normalize(String value) {
        return normalizeRegion(value);
    }

    /** 国家级站点统一使用“国家”，兼容历史数据或外部传入的“全国”。 */
    public static String normalizeRegion(String value) {
        if (value == null) {
            return "";
        }
        String region = value.trim();
        return "全国".equals(region) ? "国家" : region;
    }
}
