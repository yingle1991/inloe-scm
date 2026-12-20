package com.inloe.poc.bid.tools;

import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 参数白名单校验：模型/网关只允许传 spec 声明的参数，未知键一律拒绝，避免参数注入。
 */
@Component
public class BidToolValidator {

    private static final int MAX_STRING_LENGTH = 4000;

    public void validate(BidToolSpec spec, Map<String, Object> params) {
        Map<String, Object> input = params == null ? Map.of() : params;
        for (String key : input.keySet()) {
            if (spec.param(key) == null) {
                throw BidToolException.unknownParam("工具 " + spec.name() + " 不支持参数：" + key);
            }
        }
        for (BidToolParam param : spec.params()) {
            Object value = input.get(param.name());
            if (value == null || (value instanceof String s && s.isBlank())) {
                if (param.required()) {
                    throw BidToolException.badParam("缺少必填参数：" + param.name());
                }
                continue;
            }
            checkType(spec, param, value);
        }
    }

    private void checkType(BidToolSpec spec, BidToolParam param, Object value) {
        String where = spec.name() + "." + param.name();
        switch (param.type()) {
            case "string" -> {
                if (!(value instanceof String s)) {
                    throw BidToolException.badParam(where + " 应为字符串");
                }
                if (s.length() > MAX_STRING_LENGTH) {
                    throw BidToolException.badParam(where + " 超长（上限 " + MAX_STRING_LENGTH + " 字符）");
                }
            }
            case "integer" -> {
                if (!(value instanceof Integer || value instanceof Long)) {
                    throw BidToolException.badParam(where + " 应为整数");
                }
            }
            case "number" -> {
                if (!(value instanceof Number)) {
                    throw BidToolException.badParam(where + " 应为数字");
                }
            }
            case "boolean" -> {
                if (!(value instanceof Boolean)) {
                    throw BidToolException.badParam(where + " 应为布尔值");
                }
            }
            case "enum" -> {
                if (!(value instanceof String s) || param.enumValues() == null
                        || !param.enumValues().contains(s)) {
                    throw BidToolException.badParam(where + " 取值不在枚举内：" + value);
                }
            }
            case "object" -> {
                if (!(value instanceof Map<?, ?>)) {
                    throw BidToolException.badParam(where + " 应为对象");
                }
            }
            case "array" -> {
                if (!(value instanceof List<?>)) {
                    throw BidToolException.badParam(where + " 应为数组");
                }
            }
            default -> throw BidToolException.badParam(where + " 声明了不支持的类型：" + param.type());
        }
    }
}
