package com.inloe.poc.issuer;

/**
 * 本体 7+1 语义规范分层标注（看板 #60，借《本体驱动的AI数据管理》
 * 5.4 分层思想，不上 RDF/OWL 全栈）：每条审查规则标主层，接口与
 * 规则库页面可见。1 RDF 事实定义 / 2 OWL 术语概念 / 3 SKOS 词表 /
 * 4 SWRL 事理规则 / 5 OWL-S 流程 / 6 ODRL 权限合规 / 7 SPARQL
 * 数据操作 / 8 目标与评估。映射口径：公平竞争与权限类归 6，完整性
 * 事实缺失归 1，B 语义概念判定归 2，C 外部数据核对归 7，风险
 * 预警归 8，流程时限归 5，词表同义归 3，其余 A 硬规则归 4。
 */
public final class OntologyLayers {

    private OntologyLayers() {}

    public static String layerOf(String ruleId, String part, String dimension, String judgeType) {
        String id = ruleId == null ? "" : ruleId;
        String dim = dimension == null ? "" : dimension;
        if (id.startsWith("5.")) return "6";
        if ("C".equals(judgeType)) return "7";
        if ("B".equals(judgeType)) return "2";
        if (part != null && part.contains("完整性")) return "1";
        if (part != null && part.contains("风险")) return "8";
        if (dim.contains("时限") || dim.contains("流程") || dim.contains("期限")) return "5";
        if (dim.contains("术语") || dim.contains("名称") || dim.contains("定义") || dim.contains("资格") || dim.contains("市场准入")) return "3";
        return "4";
    }

    public static String layerName(String layer) {
        return switch (layer == null ? "" : layer) {
            case "1" -> "1·RDF事实";
            case "2" -> "2·OWL术语";
            case "3" -> "3·SKOS词表";
            case "4" -> "4·SWRL事理";
            case "5" -> "5·OWL-S流程";
            case "6" -> "6·ODRL权限";
            case "7" -> "7·SPARQL操作";
            case "8" -> "8·目标评估";
            default -> "4·SWRL事理";
        };
    }
}
