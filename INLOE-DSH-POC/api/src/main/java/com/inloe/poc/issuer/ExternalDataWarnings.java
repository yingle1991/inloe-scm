package com.inloe.poc.issuer;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * C 类外部数据预警目录（#70）：20 条逐条写清缺什么外部数据、建议人工核查动作。
 *
 * <p>口径：C 类只预警不定性。文件内文本不足以判定，记「未判定-需外部数据预警」，
 * 不算通过、不算命中、不升级软闸门总体结论；外部数据接入前由审查人按本目录人工核查。
 */
public final class ExternalDataWarnings {

    public record Warning(String missingData, String manualAction) {
        public String reason(String ruleId, String ruleName) {
            return "未判定-需外部数据预警：" + ruleId + " " + ruleName
                    + "；缺外部数据：" + missingData
                    + "；建议人工核查：" + manualAction
                    + "。本条未判定，不等于通过，外部数据接入前不定性。";
        }
    }

    private static final Map<String, Warning> WARNINGS = build();

    private ExternalDataWarnings() {
    }

    private static Map<String, Warning> build() {
        Map<String, Warning> m = new LinkedHashMap<>();
        put(m, "1.1.9", "项目需求清单与准入条件对照表、潜在投标人资质分布",
                "对照需求逐项核准入条件必要性，确认无与需求无关的抬高门槛");
        put(m, "1.2.2", "行业标准/市场主流产品参数、指标必要性论证",
                "核技术指标是否有标准或履约依据，剔除无关苛刻指标");
        put(m, "1.4.1", "采购计划、预算与依法招标限额、审批记录",
                "核项目金额与采购方式是否达到公开招标条件及审批留痕");
        put(m, "1.4.7", "报名/投标供应商数量记录、终止或续行决策记录",
                "核供应商数量不足时是否按规定终止或履行续行程序");
        put(m, "1.5.5", "保证金收取与退还台账、银行流水时点",
                "抽查保证金退还时限与金额是否合规");
        put(m, "1.7.1", "领导干部插手干预登记、会议纪要与审批链记录",
                "查干预登记与决策留痕，有线索移交纪检口径核查");
        put(m, "1.7.2", "评审/经办人员利害关系申报、回避记录",
                "核利害关系申报完整性与回避执行记录");
        put(m, "1.7.3", "保密信息知悉范围、文件流转与访问日志",
                "核保密信息流转范围与异常访问记录");
        put(m, "1.7.4", "评委抽取与接触记录、评审现场录音录像",
                "核评委与投标人接触记录及评审现场留痕");
        put(m, "1.7.5", "文件审核流程记录、审核意见与整改闭环台账",
                "抽查审核意见是否实质提出并闭环，防流于形式");
        put(m, "1.7.6", "全过程监督机制文件、监督记录与问题台账",
                "核监督机制是否建立并有实际监督记录");
        put(m, "4.1.3", "资质市场供给数据、持证供应商数量",
                "核高门槛/冷门资质下潜在供应商是否充足");
        put(m, "4.2.1", "潜在投标人数量与资格分布、历史流标记录",
                "评估资格门槛下潜在投标人数量与流标风险");
        put(m, "4.2.2", "市场价格调研、历史成交价与成本测算",
                "对照市场价核最高限价合理性，防限价低于市场价致流标");
        put(m, "4.2.4", "同类项目合理工期、工程量与施工组织测算",
                "对照合理工期核文件工期是否明显偏短");
        put(m, "4.2.5", "准入供应商名录与市场供给数据",
                "核准入条件下供应商数量是否满足竞争要求");
        put(m, "4.4.1", "领导插手干预登记与决策留痕（风险侧）",
                "与1.7.1合并核查干预登记，有线索移交纪检口径");
        put(m, "4.4.2", "评审专家库抽取记录、专家资格与回避记录",
                "核专家选取程序、资格与回避执行");
        put(m, "4.4.4", "评审录音录像设备与留存记录",
                "核评审过程录音录像是否完整留存");
        put(m, "4.4.5", "审核流程与意见闭环台账（风险侧）",
                "与1.7.5合并抽查审核实质性与闭环");
        return Map.copyOf(m);
    }

    private static void put(Map<String, Warning> m, String code, String missing, String action) {
        m.put(code, new Warning(missing, action));
    }

    public static Warning of(String ruleId) {
        return WARNINGS.getOrDefault(ruleId,
                new Warning("该规则判定所需的外部/过程数据", "由审查人结合原文与过程记录人工核查"));
    }

    public static String reason(String ruleId, String ruleName) {
        return of(ruleId).reason(ruleId, ruleName == null ? "" : ruleName);
    }

    public static int size() {
        return WARNINGS.size();
    }
}
