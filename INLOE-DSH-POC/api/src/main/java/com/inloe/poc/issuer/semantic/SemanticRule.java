package com.inloe.poc.issuer.semantic;

import java.util.Arrays;
import java.util.List;

/**
 * B 类语义判定全部 27 条：113 条负面清单标注表分型 B 的 26 条，
 * 加公平竞争审查 5.12 信用评价地区/所有制歧视（#70 接入）。
 *
 * <p>结构（去重口径，避免双报）：
 * <ul>
 *   <li>24 条主规则（primary）：真正送模型/mock 独立判定；</li>
 *   <li>2 条映射条：4.1.1 → 主规则 1.2.1、4.1.4 → 主规则 1.2.3，
 *       不独立判定、不单独报 HIT，只保留风险标签，结果归一为 NA，
 *       命中与证据看主规则（标注表备注口径）；</li>
 *   <li>1 条汇总条：1.2.6 歧视性/倾向性条款（总括），不单独判定，
 *       由 judgeAll 在倾向性主规则（1.1.3/1.2.1/1.2.3/1.2.5/4.1.5）
 *       命中 ≥2 条时派生汇总疑似；保留方式待法务确认（标注表备注）。</li>
 * </ul>
 *
 * <p>每条主规则带：判定要点（进提示词）、预筛关键词（成本控制：
 * 先按组召回相关片段再打包调用，见 SemanticBatchPlanner）、所属分组
 * （同组规则上下文相近，一次调用打包判定）。
 */
public enum SemanticRule {

    // ---------- 资格组 ----------
    IRRELEVANT_QUALIFICATION("1.1.3", "无关/冷门/已取消资质", Group.QUALIFICATION,
            "所要求资质认证与项目履约无直接关联，或属已取消许可",
            "判定要点：资格条件要求的资质、认证、许可证是否与本项目品类和履约内容无直接关联"
                    + "（如采购通用货物却要求与货物无关的行业资质），或疑似已取消的行政许可。"
                    + "与项目履约直接相关、国家强制准入或行业通用资质的，不报；文件写明资质与履约的"
                    + "关联理由的，降置信。已取消许可需外部名录核对，片段内无名录依据时只能低置信提示"
                    + "人工核对，不得断言某资质已被取消。与 4.1.5 分工：本条管资质与项目是否相关，"
                    + "4.1.5 管认证机构是否特定/非通用认可，同一证据只报更贴切的一条。",
            null, false, "资质", "认证", "许可证", "许可", "证书", "资格"),
    SPECIFIC_ORG_CERTIFICATION("4.1.5", "特定机构认证", Group.QUALIFICATION,
            "要求非国家通用认可的协会/特定机构认证",
            "判定要点：是否要求特定协会、学会、联盟或某一家机构颁发的认证/证书，且未保留"
                    + "国家通用认可或同等认证的替代空间。国家强制认证、国家通用认可（如 CMA/CNAS"
                    + "等通用认可体系）或明确同等认证可替代的，不报；认证机构名录口径待法务确认，"
                    + "片段内无法确认机构性质时降置信并提示人工核对名录。与 1.1.3 分工见该条。",
            null, false, "认证", "证书", "协会", "学会", "认可"),

    // ---------- 需求/参数组 ----------
    BRAND_MODEL("1.2.1", "品牌型号指定", Group.DEMAND,
            "参数出现品牌型号专利号，或多项参数与某品牌公开参数一致",
            "判定要点：文件是否指定特定品牌、型号、产地、原厂或特定供应商产品，"
                    + "且未保留\"或同等\"\"或相当于\"等替代空间；多项（3 项以上）参数与某品牌"
                    + "公开参数完全一致为强信号。仅描述功能性能指标、或明确品牌不限/同等产品"
                    + "可投标的，不报。出现具体品牌名或型号编码并伴随\"须采用/指定/仅限/不得替代\""
                    + "等限定措辞时疑似程度较高；仅在参数表中列参考品牌且允许同等替代的，降置信或不报。"
                    + "本条为主规则，4.1.1（参数指向品牌·风险）映射至本条，不重复上报。",
            null, false, "品牌", "型号", "原厂", "产地", "指定品牌", "专利号"),
    NONSTANDARD_SAMPLE("1.2.3", "非标样品/不必要演示", Group.DEMAND,
            "要求定制样品，或演示内容与履约能力无关",
            "判定要点：是否要求按本项目定制的非标准样品（非市场上可直接取得的标准样品），"
                    + "或要求现场演示的内容与履约能力无直接关系。标准样品、常规功能演示且与"
                    + "采购需求直接对应的，不报；样品/演示确有验收或选型必要且文件说明理由的，降置信。"
                    + "本条为主规则，4.1.4（非标准化样品·风险）映射至本条，不重复上报。",
            null, false, "样品", "演示", "样机", "封样"),
    TAILORED_PARAMS("1.2.5", "需求含特定指向描述", Group.DEMAND,
            "需求出现某投标人特有术语/产品特征/项目名称",
            "判定要点：技术需求是否出现某投标人特有术语、产品特征、项目名称，或参数组合"
                    + "异常精确（如多项参数精确到小数点后多位且要求完全一致）、独家化"
                    + "（独家/专有/专利技术、专有接口协议），或多项参数须同时满足、任一不满足即否决，"
                    + "疑似按特定供应商产品量身设定。仅为常规功能性能要求、引用国家/行业标准参数、"
                    + "或参数为区间下限（不低于/不高于）的，不报；参数精确但有明确技术必要性说明的，降置信。",
            null, false, "独家", "专有", "专利", "特有", "参数", "接口协议"),
    TENDENCY_SUMMARY("1.2.6", "歧视性/倾向性条款(总括)", Group.DEMAND,
            "资格/参数等方面整体呈现倾向性",
            "总括条：与 1.1.x/1.2.1/4.1.x 重叠，不单独判定、不单独送模型；"
                    + "由 judgeAll 在倾向性主规则命中 ≥2 条时派生汇总疑似标签，保留方式待法务确认。",
            null, true, "倾向性", "歧视性"),
    BRAND_PARAM_RISK("4.1.1", "参数指向品牌(风险)", Group.DEMAND,
            "多项参数与某品牌公开参数完全一致",
            "去重映射条：映射至主规则 1.2.1，不独立判定，保留风险标签；命中与证据见 1.2.1。",
            "1.2.1", false, "品牌", "型号"),
    NONSTANDARD_SAMPLE_RISK("4.1.4", "非标准化样品(风险)", Group.DEMAND,
            "要求按项目定制的非标准样品",
            "去重映射条：映射至主规则 1.2.3，不独立判定；命中与证据见 1.2.3。",
            "1.2.3", false, "样品"),

    // ---------- 评标组 ----------
    EVALUATION_METHOD("1.3.1", "评标方法选择不当", Group.SCORING,
            "通用项目未用最低评标价法，或复杂项目未用综合评分法",
            "判定要点：评标方法与项目性质是否明显不匹配：通用、标准化、技术规格明确的项目"
                    + "未采用最低评标价法，或技术复杂、服务要求差异大的项目未采用综合评分法。"
                    + "通用与复杂的界定口径待法务确认，片段内看不出项目性质的，不报；文件已说明"
                    + "方法选择理由的，降置信。只在方法与项目性质在片段内可对照时报。",
            null, false, "评标方法", "最低评标价", "综合评分", "评标办法"),
    PRICE_FORMULA_ILLEGAL("1.3.2", "价格分公式违规", Group.SCORING,
            "价格分未采用低价优先计算或公式不合理",
            "判定要点：价格分计算是否未采用低价优先（报价越低得分应越高），如报价越高得分越高、"
                    + "以最高价为基准给高分、价格分与报价正相关，或公式明显不合理。与 3.2.3 分工："
                    + "本条管公式本身的合法性/合理性，3.2.3 管公式与文字描述是否一致，同一证据只报一条。"
                    + "公式为常规低价优先算法（基准价法等）的，不报；片段内公式不完整的，降置信。",
            null, false, "价格分", "评标价", "报价得分", "价格公式", "基准价"),
    IRRELEVANT_SCORING_FACTOR("1.3.6", "无关评分因素", Group.SCORING,
            "成立年限/员工人数/缴税等无关因素加分",
            "判定要点：评分因素是否与履约能力无直接关联，如成立年限、员工人数、纳税额/缴税、"
                    + "注册地等被设为加分项。与履约直接相关的业绩、技术、服务方案等评分项不报；"
                    + "因素与项目规模/履约确有关联且文件说明理由的，降置信。",
            null, false, "加分", "成立年限", "员工人数", "纳税", "缴税", "评分"),
    UNQUANTIFIED_SCORE("1.3.7", "分值无量化指标对应", Group.SCORING,
            "评分项仅定性描述，无与分值对应的量化标准",
            "判定要点：评分项是否只有定性描述（如\"优/良/差\"\"酌情给分\"\"综合考虑\"）而无与分值"
                    + "对应的量化标准或分档依据。已有量化指标、分档标准或明确扣分规则的，不报；"
                    + "片段可能只是评分细则的一部分、量化标准或在其他章节时，降置信并提示人工核对全文。",
            null, false, "评分", "得分", "分值", "量化", "酌情", "评委"),
    CREDIT_EVALUATION_DISCRIMINATION("5.12", "信用评价地区/所有制歧视", Group.SCORING,
            "信用评价标准/监管措施按所在地区或所有制形式区别对待",
            "判定要点：信用评价标准、信用分/信用等级应用或监管措施是否按投标人所在地区"
                    + "（本地/外地、注册地、属地）或所有制形式（国有/民营、外资等）区别对待，"
                    + "如本地企业信用加分、外地企业信用扣分、国有企业信用等级自动上调、民营企业"
                    + "须额外提供信用担保，或同一失信行为因地区/所有制不同采取不同监管措施。"
                    + "对所有投标人统一适用的信用评价标准、依法依规的失信惩戒、与履约风险直接相关"
                    + "且标准一致的信用要求，不报；仅出现信用评价但无地区/所有制差别表述的，不报；"
                    + "差别待遇有明确法规依据且文件写明依据的，降置信并提示人工核对依据。"
                    + "与 5.6 分工：本条管信用评价体系差异，5.6 管一般评分表述歧视；与 1.3.6 分工："
                    + "注册地等无关因素直接加分归 1.3.6，信用评价口径本身区别对待归本条，同一证据只报更贴切的一条。",
            null, false, "信用评价", "信用分", "信用等级", "信用", "所有制", "国有企业", "民营企业", "本地企业", "外地企业"),

    // ---------- 采购方式组 ----------
    NEGOTIATION_METHOD("1.4.3", "谈判/磋商适用情形不符", Group.METHOD,
            "不满足制度规定的谈判/磋商适用情形",
            "判定要点：采用竞争性谈判/竞争性磋商的适用理由是否明显不成立、未说明，"
                    + "或理由与采购内容明显矛盾。适用情形枚举以企业采购管理制度为准，片段内"
                    + "无制度条文时不得臆造条文内容：只在理由缺失、明显不充分或自相矛盾时低置信"
                    + "提示人工核对制度；理由具体且与情形对应的，不报。",
            null, false, "竞争性谈判", "竞争性磋商", "谈判采购", "磋商"),
    SINGLE_SOURCE_METHOD("1.4.4", "单一来源适用情形不符", Group.METHOD,
            "不满足单一来源适用情形，或未论证未履行决策程序",
            "判定要点：单一来源采购的唯一性主张是否缺乏论证、未见决策程序说明，"
                    + "或理由明显不成立（如通用货物却主张唯一来源）。唯一性需市场数据佐证，"
                    + "论证口径待法务确认：片段内无论证/程序记载时降置信提示人工核对，"
                    + "不得臆造制度条文；论证与程序记载完整的，不报。",
            null, false, "单一来源"),
    DIRECT_PURCHASE_METHOD("1.4.5", "直接采购适用情形不符", Group.METHOD,
            "不满足直接采购适用情形",
            "判定要点：直接采购的适用理由是否缺失、明显不充分或与采购内容矛盾。"
                    + "适用情形以企业采购管理制度为准，不得臆造条文：只在理由缺失或明显"
                    + "不成立时低置信提示人工核对制度；理由具体对应的，不报。",
            null, false, "直接采购", "直采"),
    INQUIRY_METHOD("1.4.6", "询比价/竞价条件不满足", Group.METHOD,
            "标准化/供应商数/价格透明等适用条件不满足仍采用",
            "判定要点：询比价/竞价采购的适用条件（需求标准化、供应商数量充足、价格透明等）"
                    + "是否明显不满足仍采用，如需求非标准化、潜在供应商明显不足。供应商数量需外部"
                    + "数据辅助，片段内无依据时降置信；条件记载完整且对应的，不报，不得臆造制度条文。",
            null, false, "询比", "竞价", "询价"),

    // ---------- 一致性组（跨片段对照，整组打包送同一批候选片段） ----------
    PRICE_FORMULA_INCONSISTENT("3.2.3", "价格公式与描述不一致", Group.CONSISTENCY,
            "公式与评标办法文字描述不一致",
            "判定要点：价格分公式与评标办法文字描述是否互相矛盾，如文字说低价优先、"
                    + "公式却给高价高分，或文字与公式的基准价口径不同。与 1.3.2 分工："
                    + "本条只管一致性，公式本身不合理归 1.3.2。片段内公式与描述只有其一、"
                    + "无法对照的，不报；对照关系不确定的，降置信。",
            null, false, "价格分", "公式", "评标办法"),
    QUALIFICATION_ABOVE_SCORING("3.3.1", "资格高于评分指标", Group.CONSISTENCY,
            "资格要求高于评分标准中相关指标",
            "判定要点：资格条件门槛是否高于评分标准中同一指标的最高档要求"
                    + "（如资格要求业绩金额高于评分满分档的业绩金额），使评分档位失去意义。"
                    + "片段内资格与评分两处指标无法对照的，不报；指标口径可能不同的，降置信。",
            null, false, "资格", "评分", "门槛"),
    SCORING_NOT_COVER_TECH("3.3.2", "技术与评分不对应", Group.CONSISTENCY,
            "评分细则未覆盖核心技术参数",
            "判定要点：评分细则是否未覆盖文件提出的核心技术参数/关键需求，"
                    + "或评分项与技术需求明显脱节。片段内看不到核心参数清单或评分细则全貌的，"
                    + "不报或降置信并提示人工核对全文；核心参数已在评分中对应的，不报。",
            null, false, "技术参数", "评分细则", "评分", "核心参数"),
    CONTRACT_DEVIATES("3.3.3", "合同背离招标文件", Group.CONSISTENCY,
            "合同条款与招标文件实质性背离",
            "判定要点：合同条款是否与招标文件实质性内容背离，如付款比例、履约期限、"
                    + "验收标准、违约责任等与招标文件对应条款不一致。片段内合同与招标条款"
                    + "无法对照的，不报；仅为细化补充、无实质冲突的，不报；对照不确定的，降置信。",
            null, false, "合同", "付款", "履约期限"),
    ATTACHMENT_INCONSISTENT("3.3.4", "附件与正文不一致", Group.CONSISTENCY,
            "附件模板与正文要求不一致",
            "判定要点：附件/模板（如投标文件格式、承诺函、报价表）与正文要求是否不一致，"
                    + "如年限、数量、金额、提交材料清单对不上。片段内附件与正文无法对照的，不报；"
                    + "仅格式排版差异的，不报。",
            null, false, "附件", "模板", "格式"),
    DEMAND_BEYOND_SCOPE("3.3.5", "需求与范围不一致", Group.CONSISTENCY,
            "技术需求超出或偏离项目范围",
            "判定要点：技术需求是否超出或偏离项目范围/采购范围，如范围外的新增系统、"
                    + "与项目目标无关的功能要求。片段内看不到项目范围定义的，不报；"
                    + "需求属范围内的合理细化的，不报；边界不清的，降置信。",
            null, false, "项目范围", "采购范围", "技术需求", "需求范围", "服务范围"),
    STAFFING_MISMATCH("3.4.5", "人员配置与工作量不匹配", Group.CONSISTENCY,
            "要求人员数量与项目规模/工作量明显不匹配",
            "判定要点：要求的人员数量/驻场配置与项目规模、工作量是否明显不匹配"
                    + "（明显过多抬高成本，或明显过少无法履约）。无量化阈值（待补充），"
                    + "只在数量与规模在片段内可对照且差距明显时报，置信度从低；"
                    + "看不到项目规模的，不报。",
            null, false, "人员", "配备", "驻场", "工作量", "项目组"),

    // ---------- 履约风险组 ----------
    VAGUE_ACCEPTANCE("4.3.1", "验收标准模糊", Group.RISK,
            "验收使用主观表述无量化指标与检测方法",
            "判定要点：验收条款是否使用主观表述（如\"以甲方满意为准\"\"运行良好\"）"
                    + "而无量化指标与检测方法。已有量化验收指标、检测方法或引用标准的，不报；"
                    + "量化标准可能在技术需求等其他章节的，降置信并提示人工核对全文。",
            null, false, "验收"),
    UNLIMITED_CHANGE("4.3.2", "无限变更无补偿", Group.RISK,
            "甲方可无条件变更且未约定补偿机制",
            "判定要点：是否约定甲方/采购人可无条件、无限变更需求或范围，且未约定"
                    + "费用/工期补偿机制，或变更成本一律由乙方承担。变更有程序约束且"
                    + "约定补偿/协商机制的，不报；补偿条款可能在其他章节的，降置信。",
            null, false, "变更", "补偿"),
    ONE_SIDED_BREACH("4.3.3", "违约责任不对等", Group.RISK,
            "仅约定乙方违约责任，甲方责任缺失",
            "判定要点：违约责任是否仅约定乙方/供应商责任，甲方/采购人责任缺失或明显不对等。"
                    + "双方责任均有约定的，不报；甲方责任可能在其他条款的，降置信并提示"
                    + "人工核对全文，不得仅凭片段缺失断言全文缺失。",
            null, false, "违约", "责任");

    /** 批量判定分组：同组规则上下文相近，候选片段合并后一次调用打包判定。 */
    public enum Group {
        QUALIFICATION("资格"),
        DEMAND("需求/参数"),
        SCORING("评标"),
        METHOD("采购方式"),
        CONSISTENCY("一致性"),
        RISK("履约风险");

        private final String label;

        Group(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /** 1.2.6 汇总派生的倾向性主规则编码（标注表：与 1.1.x/1.2.1/4.1.x 重叠）。 */
    public static final List<String> TENDENCY_PRIMARY_CODES =
            List.of("1.1.3", "1.2.1", "1.2.3", "1.2.5", "4.1.5");

    private final String code;
    private final String name;
    private final Group group;
    private final String description;
    private final String judgePoints;
    private final String mappedToCode;
    private final boolean summaryOnly;
    private final List<String> prescreenKeywords;

    SemanticRule(String code, String name, Group group, String description, String judgePoints,
            String mappedToCode, boolean summaryOnly, String... prescreenKeywords) {
        this.code = code;
        this.name = name;
        this.group = group;
        this.description = description;
        this.judgePoints = judgePoints;
        this.mappedToCode = mappedToCode;
        this.summaryOnly = summaryOnly;
        this.prescreenKeywords = List.of(prescreenKeywords);
    }

    public String code() {
        return code;
    }

    public String ruleName() {
        return name;
    }

    public Group group() {
        return group;
    }

    public String description() {
        return description;
    }

    /** 判定要点（提示词正文，源自标注表判定点简述+备注分工）。 */
    public String judgePoints() {
        return judgePoints;
    }

    /** 映射条指向的主规则编码；主规则/汇总条为 null。 */
    public String mappedToCode() {
        return mappedToCode;
    }

    public boolean isMapped() {
        return mappedToCode != null;
    }

    /** 汇总条（1.2.6）：不单独判定，由 judgeAll 派生。 */
    public boolean isSummaryOnly() {
        return summaryOnly;
    }

    /** 主规则：真正独立判定（24 条）。 */
    public boolean isPrimary() {
        return !isMapped() && !summaryOnly;
    }

    /** 预筛关键词：片段命中任一才算本条候选（成本控制，见 SemanticBatchPlanner）。 */
    public List<String> prescreenKeywords() {
        return prescreenKeywords;
    }

    public boolean prescreenHit(String segment) {
        if (segment == null || segment.isBlank()) {
            return false;
        }
        return prescreenKeywords.stream().anyMatch(segment::contains);
    }

    public static List<SemanticRule> primaryRules() {
        return Arrays.stream(values()).filter(SemanticRule::isPrimary).toList();
    }

    public static List<SemanticRule> mappedRules() {
        return Arrays.stream(values()).filter(SemanticRule::isMapped).toList();
    }

    /** 映射到本条的映射条编码（风险标签），如 1.2.1 → [4.1.1]。 */
    public List<String> mappedFromCodes() {
        return Arrays.stream(values())
                .filter(r -> code.equals(r.mappedToCode))
                .map(SemanticRule::code)
                .toList();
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
