package com.inloe.poc.issuer.semantic;

/**
 * B 类语义判定首两条规则。
 * 编码对齐 113 条负面清单：1.2.1 技术参数指向品牌/型号，1.2.5 需求含特定指向描述（量身定制）。
 */
public enum SemanticRule {

    BRAND_MODEL("1.2.1", "品牌型号指定",
            "采购文件是否指定特定品牌、型号、产地或供应商，且未保留同等替代空间"),
    TAILORED_PARAMS("1.2.5", "量身定制参数",
            "技术参数组合是否异常精确、独家化，疑似按特定供应商产品量身设定");

    private final String code;
    private final String name;
    private final String description;

    SemanticRule(String code, String name, String description) {
        this.code = code;
        this.name = name;
        this.description = description;
    }

    public String code() {
        return code;
    }

    public String ruleName() {
        return name;
    }

    public String description() {
        return description;
    }

    public static SemanticRule byCode(String code) {
        if (code == null) {
            return null;
        }
        for (SemanticRule rule : values()) {
            if (rule.code.equals(code.trim())) {
                return rule;
            }
        }
        return null;
    }
}
