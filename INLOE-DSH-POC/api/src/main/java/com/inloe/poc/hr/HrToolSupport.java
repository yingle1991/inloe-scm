package com.inloe.poc.hr;

import com.inloe.poc.bid.tools.BidToolException;
import java.util.Map;

/** HR 工具参数解析与边界校验。 */
final class HrToolSupport {

    private HrToolSupport() {
    }

    static String text(Map<String, Object> params, String key) {
        return params.get(key) instanceof String s ? s.trim() : null;
    }

    static Integer asInt(Map<String, Object> params, String key) {
        return params.get(key) instanceof Number n ? Integer.valueOf(n.intValue()) : null;
    }

    static Double asDouble(Map<String, Object> params, String key) {
        return params.get(key) instanceof Number n ? Double.valueOf(n.doubleValue()) : null;
    }

    static String requiredText(Map<String, Object> params, String key, int maxLength) {
        String value = text(params, key);
        if (value == null || value.isEmpty()) {
            throw BidToolException.badParam("缺少必填参数：" + key);
        }
        if (value.length() > maxLength) {
            throw BidToolException.badParam(key + " 超长（上限 " + maxLength + " 字符）");
        }
        if (value.chars().anyMatch(ch -> (ch < 0x20 && ch != '\t' && ch != '\n' && ch != '\r') || ch == 0x7f)) {
            throw BidToolException.badParam(key + " 含非法控制字符");
        }
        return value;
    }

    static String noLeadingDash(String value, String key) {
        if (value.startsWith("-")) {
            throw BidToolException.badParam(key + " 不能以 - 开头");
        }
        return value;
    }

    static void checkRange(String key, Integer value, int min, int max) {
        if (value != null && (value < min || value > max)) {
            throw BidToolException.badParam(key + " 取值范围 " + min + ".." + max);
        }
    }

    static void checkRange(String key, Double value, double min, double max) {
        if (value != null && (value < min || value > max)) {
            throw BidToolException.badParam(key + " 取值范围 " + min + ".." + max);
        }
    }
}
