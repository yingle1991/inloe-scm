package com.inloe.poc.issuer.engine;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * 判定点定义（数据驱动、执行器类型封闭集，dev-plan §3.3）。
 * 不用脚本引擎/SpEL：新判定形态=新增执行器类型（走代码发布），
 * 阈值/词表调整=改 params 数据（走规则版本发布）。
 */
public record RuleCheckpoint(
        String checkpointId,
        String ruleId,
        String ruleName,
        String riskLevel,
        ExecutorType executorType,
        ThresholdKind thresholdKind,
        Map<String, Object> params) {

    public enum ExecutorType {
        KEYWORD, NUMERIC, DATE_INTERVAL, COMPLETENESS, SCORE_ARITH, CROSS_FIELD, SEMANTIC, EXTERNAL
    }

    /** 法规红线 / 经验预警 / 无阈值（完整性要素类），落判定点级。 */
    public enum ThresholdKind {
        LEGAL, EXPERIENCE, NONE
    }

    public BigDecimal decimalParam(String key) {
        Object v = params == null ? null : params.get(key);
        if (v == null) {
            return null;
        }
        return v instanceof BigDecimal bd ? bd : new BigDecimal(v.toString());
    }

    public String stringParam(String key, String defaultValue) {
        Object v = params == null ? null : params.get(key);
        return v == null ? defaultValue : v.toString();
    }

    public boolean booleanParam(String key, boolean defaultValue) {
        Object v = params == null ? null : params.get(key);
        return v == null ? defaultValue : Boolean.parseBoolean(v.toString());
    }

    /** 字符串列表参数（词表/同义词组/适用方式等）；未配置返回空表。 */
    public List<String> listParam(String key) {
        Object v = params == null ? null : params.get(key);
        if (v instanceof List<?> list) {
            return list.stream().map(String::valueOf).toList();
        }
        return v == null ? List.of() : List.of(v.toString());
    }

    /** 同义词组参数：每组任一命中算该组满足（完整性多要素）。 */
    @SuppressWarnings("unchecked")
    public List<List<String>> groupsParam(String key) {
        Object v = params == null ? null : params.get(key);
        if (v instanceof List<?> list && !list.isEmpty() && list.get(0) instanceof List<?>) {
            return (List<List<String>>) list;
        }
        return List.of();
    }
}
