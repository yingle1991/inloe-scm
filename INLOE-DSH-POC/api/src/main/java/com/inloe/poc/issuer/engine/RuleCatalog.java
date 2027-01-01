package com.inloe.poc.issuer.engine;

import com.inloe.poc.issuer.engine.RuleCheckpoint.ExecutorType;
import com.inloe.poc.issuer.engine.RuleCheckpoint.ThresholdKind;
import com.inloe.poc.issuer.facts.DocumentFacts;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A 类规则目录（W2）：按标注表 issuer-rule-annotation.csv 把独立可判定的 A 类规则
 * 编码为判定点（编号/等级/阈值类型/参数与标注表一致）。
 * 覆盖 65 条独立规则、73 个判定点（keyword18/numeric9/date_interval9/score_arith5/
 * cross_field2/completeness22，按规则计；个别规则多判定点）。
 * 其中 5.x 公平竞争审查 11 条 A 类（5.1–5.11，keyword，5.11 双判定点）依据
 * 《公平竞争审查条例》（国务院令第 783 号）第八至十一条与《招标投标领域公平
 * 竞争审查规则》（八部门令第 16 号）第五至十一条；5.12 信用评价歧视为 B 类，
 * 只在标注表/种子登记待语义判定，不在本目录编码。法规原文以政策措施为审查
 * 对象，企业招标文件参照适用（招投标规则第二十条），定性口径待法务确认。
 * 未覆盖 13 条见 {@link #uncoveredA()}：去重映射与互补复核不双报 11 条、
 * 需外部审批记录 1 条、视项目只提示 1 条。
 * 字段契约见 {@link FieldNames}；字段未抽取时判定点记 UNJUDGED，不硬判。
 * 正式规则库后续由导入工具生成并版本化，本目录为 P0 数据驱动编码版。
 *
 * <p>文件类型分流（2026-12-29 真实样本回测）：完整性规则集按 {@link DocumentType}
 * 挂载，非完整文件结构上不承载的要素记 NA 并明示原因，其余完整性命中降提示级
 * （WARNING），不套招标文件完整性清单报致命。见 {@link #applyDocumentType}。
 */
public final class RuleCatalog {

    private RuleCatalog() {
    }

    private static final String FATAL = "fatal";
    private static final String SERIOUS = "serious";
    private static final String GENERAL = "general";
    private static final String SUGGESTION = "suggestion";

    /** 适用方式：除直接采购外（标注表 2.x 多数要素）。 */
    private static final List<String> EXCEPT_DIRECT =
            List.of("招标", "竞价", "询比价", "谈判磋商", "单一来源");

    public static List<RuleCheckpoint> checkpoints() {
        return ALL;
    }

    /**
     * 审查入口文件类型：完整采购文件 / 询价公告 / 需求附件 / 处置文件。
     * 缺省与无法识别一律 TENDER，兼容旧调用（旧请求不带该字段按完整文件全量审查）。
     */
    public enum DocumentType {
        TENDER("完整采购文件"),
        INQUIRY("询价公告"),
        REQUIREMENT_ATTACHMENT("需求附件"),
        DISPOSAL("处置文件");

        private final String label;

        DocumentType(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }

        /** 枚举名（大小写不敏感）与中文名均可；空/未知回退 TENDER 不抛错。 */
        public static DocumentType fromString(String value) {
            if (value == null || value.isBlank()) {
                return TENDER;
            }
            String v = value.trim();
            for (DocumentType type : values()) {
                if (type.name().equalsIgnoreCase(v) || type.label.equals(v)) {
                    return type;
                }
            }
            if (v.contains("询价")) {
                return INQUIRY;
            }
            if (v.contains("需求") || v.contains("附件")) {
                return REQUIREMENT_ATTACHMENT;
            }
            if (v.contains("处置") || v.contains("报废")) {
                return DISPOSAL;
            }
            return TENDER;
        }
    }

    /**
     * 各文件类型下不适用的完整性判定点（结构上不承载该要素，记 NA 不判缺失）。
     * 非完整性判定点（keyword/numeric/date/score/cross）不分流：排斥性条款在任何
     * 文件里都该报，字段缺失类自然记 UNJUDGED，不产生致命噪音。
     */
    public static Set<String> completenessNaCheckpoints(DocumentType type) {
        DocumentType t = type == null ? DocumentType.TENDER : type;
        return switch (t) {
            case TENDER -> Set.of();
            // 询价公告本身即公告（2.1 保留并认「询价公告」说法）；须知/资格格式/
            // 评标办法/合同条款/文件格式/会签/方式说明不由公告承载
            case INQUIRY -> Set.of("2.2#1", "2.3#1", "2.5#1", "2.6#1", "2.7#1",
                    "2.10#1", "2.15#1");
            // 处置文件：报价/质疑/有效期/无效情形/廉洁/关联回避/异常低价保留；
            // 最高限价（处置是底价逻辑）、绿色节能采购、质保/IP/质保金退还不适用
            case DISPOSAL -> Set.of("2.2#1", "2.3#1", "2.5#1", "2.6#1", "2.7#1",
                    "2.10#1", "2.15#1", "2.16#1", "1.2.7#1", "2.18#1", "3.1.6#1",
                    "4.3.5#1", "1.6.3#2");
            // 需求附件只承载需求本身：需求描述/绿色节能/质保起算/IP 保留，其余全 NA
            case REQUIREMENT_ATTACHMENT -> {
                Set<String> keep = Set.of("2.4#1", "1.2.7#1", "2.18#1", "3.1.6#1", "4.3.5#1");
                Set<String> na = new java.util.LinkedHashSet<>();
                for (RuleCheckpoint cp : ALL) {
                    if (cp.executorType() == ExecutorType.COMPLETENESS
                            && !keep.contains(cp.checkpointId())) {
                        na.add(cp.checkpointId());
                    }
                }
                yield Set.copyOf(na);
            }
        };
    }

    /**
     * 按文件类型挂规则集（结果后处理，不增删判定点，轨迹逐条保留）：
     * 1) 不适用完整性项 → NA，明示文件类型原因（不报缺失、不进致命）；
     * 2) 非完整文件其余完整性命中 → WARNING 提示级；
     * 3) 2.10 会签命中记 NA（#75）：会签是流程轨迹核对、不在文件正文，
     *    23份回测完整文件16/16必报纯噪音，改轨迹核对口径不落命中；
     * 4) 绿色节能 1.2.7 与 2.18 同报缺失时合并去重，只报一条。
     */
    public static List<CheckResult> applyDocumentType(List<CheckResult> results, DocumentType type) {
        DocumentType t = type == null ? DocumentType.TENDER : type;
        Set<String> na = completenessNaCheckpoints(t);
        Map<String, RuleCheckpoint> byCheckpoint = new LinkedHashMap<>();
        for (RuleCheckpoint cp : ALL) {
            byCheckpoint.put(cp.checkpointId(), cp);
        }
        List<CheckResult> routed = new ArrayList<>(results.size());
        for (CheckResult r : results) {
            RuleCheckpoint cp = byCheckpoint.get(r.checkpointId());
            String ruleName = cp == null ? r.ruleId() : cp.ruleName();
            if (na.contains(r.checkpointId())) {
                routed.add(new CheckResult(r.ruleId(), r.checkpointId(),
                        CheckResult.Outcome.NA, CheckResult.Certainty.HARD,
                        "文件类型=" + t.name() + "（" + t.label() + "）",
                        "仅完整采购文件(TENDER)适用",
                        ruleName + "：文件类型为" + t.label()
                                + "，非完整采购文件，本完整性要素不适用，不判缺失",
                        null));
            } else if (r.outcome() == CheckResult.Outcome.HIT && "2.10#1".equals(r.checkpointId())) {
                routed.add(new CheckResult(r.ruleId(), r.checkpointId(),
                        CheckResult.Outcome.NA, CheckResult.Certainty.HARD,
                        r.measuredValue(), "审查轨迹核对",
                        ruleName + "：会签审批为流程轨迹核对，不在采购文件正文内，"
                                + "本轮记不适用，请在审查轨迹/审批记录中核对，不报文件要素缺失",
                        null));
            } else if (r.outcome() == CheckResult.Outcome.HIT && t != DocumentType.TENDER
                    && cp != null && cp.executorType() == ExecutorType.COMPLETENESS) {
                routed.add(new CheckResult(r.ruleId(), r.checkpointId(), r.outcome(),
                        CheckResult.Certainty.WARNING, r.measuredValue(), r.thresholdValue(),
                        r.message() + "（文件类型为" + t.label()
                                + "，非完整采购文件，完整性项降为提示级）",
                        r.evidenceQuote()));
            } else {
                routed.add(r);
            }
        }
        return dedupeResults(routed);
    }

    /**
     * 绿色节能去重：1.2.7（未落实绿色节能要求）与 2.18（要素缺失-绿色节能采购要求）
     * 同一缺失双报时只保留 2.18 一条，1.2.7 记 NA 并明示合并去向；
     * 仅一条命中（另一条要素存在）时不去重，保留真实命中。
     */
    public static List<CheckResult> dedupeResults(List<CheckResult> results) {
        boolean hit127 = results.stream().anyMatch(r -> "1.2.7#1".equals(r.checkpointId())
                && r.outcome() == CheckResult.Outcome.HIT);
        boolean hit218 = results.stream().anyMatch(r -> "2.18#1".equals(r.checkpointId())
                && r.outcome() == CheckResult.Outcome.HIT);
        if (!hit127 || !hit218) {
            return results;
        }
        List<CheckResult> out = new ArrayList<>(results.size());
        for (CheckResult r : results) {
            if ("1.2.7#1".equals(r.checkpointId()) && r.outcome() == CheckResult.Outcome.HIT) {
                out.add(new CheckResult(r.ruleId(), r.checkpointId(),
                        CheckResult.Outcome.NA, CheckResult.Certainty.HARD,
                        r.measuredValue(), r.thresholdValue(),
                        "未落实绿色节能要求：与 2.18「要素缺失-绿色节能采购要求」重复报同一缺失，"
                                + "已合并去重，只报一条（见 2.18）",
                        null));
            } else {
                out.add(r);
            }
        }
        return out;
    }

    /**
     * 关键日期缺失单列提示（不混 UNJUDGED、不落命中）：截止/开标日期不在文件内
     * （如「以平台公告为准」）时明示，等标期等日期规则无法仅凭本文件判定，
     * 需以平台公告核对。需求附件不承载关键日期，只明示口径不报缺失。
     */
    public static List<String> keyDateNotices(DocumentFacts facts, DocumentType type) {
        DocumentType t = type == null ? DocumentType.TENDER : type;
        if (t == DocumentType.REQUIREMENT_ATTACHMENT) {
            return List.of("【关键日期提示】需求附件不承载截止/开标日期，"
                    + "关键日期以主文件/平台公告为准，本轮不单列缺失。");
        }
        String text = facts.get(FieldNames.DOCUMENT_TEXT)
                .map(f -> f.valueText() == null ? "" : f.valueText()).orElse("");
        boolean external = List.of("以平台公告为准", "以公告为准", "见平台公告",
                "平台公告为准", "另行通知", "以通知为准").stream().anyMatch(text::contains);
        String externalNote = external
                ? "（文件表述为以平台公告为准/另行通知类，日期不在文件内）" : "";
        List<String> notices = new ArrayList<>();
        boolean deadlinePresent = facts.bidDeadline().isPresent()
                || facts.get(FieldNames.BID_DEADLINE_AT).isPresent();
        if (!deadlinePresent) {
            notices.add("【关键日期提示】投标/报价截止日期未在文件内检出" + externalNote
                    + "：等标期等日期规则无法仅凭本文件判定，请以平台公告核对后确认，"
                    + "不与未判定混报。");
        }
        boolean openingPresent = facts.openBidDate().isPresent()
                || facts.get(FieldNames.BID_OPENING_AT).isPresent();
        if (!openingPresent) {
            notices.add("【关键日期提示】开标/开启日期未在文件内检出" + externalNote
                    + "：截止与开标同时性等规则无法仅凭本文件判定，请以平台公告核对后确认，"
                    + "不与未判定混报。");
        }
        return notices;
    }

    /** 未覆盖 A 类及原因（与标注表去重/互补复核口径一致，不双报）。 */
    public static List<String> uncoveredA() {
        return List.of(
                "4.1.2 业绩限定行业/区域/甲方：去重映射至主规则 1.1.4，不独立判定",
                "4.1.6 售后网点作资格条件：去重映射至主规则 1.2.4，不独立判定",
                "4.4.3 未建关联回避机制：去重映射至主规则 1.1.10，不独立判定",
                "3.4.2 保证金超上限(数值链)：与 1.6.1 互补复核，不双报",
                "3.4.3 质保金超比例(数值链)：与 1.6.3 互补复核，不双报",
                "3.1.2 获取至截止间隔不足：与 1.5.1/1.5.2 互补复核，不双报",
                "3.1.5 有效期未覆盖全流程：与 1.5.4 互补复核，不双报",
                "3.1.7 公示期不足(逻辑链)：与 1.5.6 互补复核，不双报",
                "3.1.8 签约时限超限(逻辑链)：与 1.5.7 互补复核，不双报",
                "3.2.4 重复扣分/倒扣超限：与 1.3.4 互补复核，不双报（重复扣分认定需语义辅助）",
                "3.2.5 子项和不等于满分：与 1.3.5 互补复核，不双报",
                "1.4.2 应招标未经审批改非招标：需审批记录等过程数据，无数据时按标注表降未判定，暂不编码",
                "2.12 要素缺失-样品/封样要求说明：视项目要素，标注表定只提示不判缺失，暂不编码");
    }

    private static final List<RuleCheckpoint> ALL = List.of(
            // ---------- keyword（18 条：原 7 条 + 公平竞争 5.1–5.11） ----------
            kw("1.1.1", "所有制歧视", FATAL,
                    List.of("须为国有企业", "仅限国有企业", "限国有企业参加", "国有企业优先",
                            "国有控股企业优先", "民营企业不得参加", "私营企业不得", "外资企业不得参加"),
                    p()),
            kw("1.1.4", "限定地域/行业业绩", FATAL,
                    List.of("本市业绩", "本省业绩", "本地区业绩", "本行政区域内业绩",
                            "须具有本行业业绩", "仅限本行业业绩", "特定行业业绩"),
                    p("exceptionWords", List.of("或同等业绩", "等效业绩", "类似业绩可替代"))),
            kw("1.1.5", "排斥联合体", SERIOUS,
                    List.of("不接受联合体", "禁止联合体", "联合体投标不予受理",
                            "各成员均须具备全部资质", "联合体各方均须具备"),
                    p("forceSuspect", true)),
            kw("1.1.6", "限定社保地/分支机构地", SERIOUS,
                    List.of("本地缴纳社保", "在本市缴纳社保", "本地区缴纳社保",
                            "本地设立分支机构", "在本市设立分支机构", "本地分支机构"),
                    p()),
            kw("1.1.7", "规模条件作资格要求", GENERAL,
                    List.of("年纳税额", "纳税额须达到", "从业人员须达到", "从业人员不少于",
                            "利润总额不低于", "利润须达到"),
                    p()),
            kw("1.2.4", "售后能力设为资格门槛", SERIOUS,
                    List.of("在本地设有服务机构", "本地服务机构", "本地售后服务机构",
                            "本市服务网点", "本地售后网点"),
                    p("requiredSection", "资格")),
            kw("1.6.2", "拒绝非现金保证形式", SERIOUS,
                    List.of("仅接受现金", "仅以现金形式", "不得以保函形式", "不接受保函",
                            "不接受保证保险", "仅接受银行转账", "只接受银行转账"),
                    p()),
            // 公平竞争审查 5.x（依据见类注释；与 1.1.1/1.1.4/1.1.6/1.2.1/1.6.2 去重分工见标注表备注）
            kw("5.1", "限定特定经营者/预选库名录", FATAL,
                    List.of("只能由指定供应商", "指定供应商参加投标", "须从预选库中选择",
                            "预选库内选择", "备选名录内选择", "限于备选名录",
                            "本地区创新产品名单", "优先采购产品名单"),
                    p()),
            kw("5.2", "地域准入限制(注册地/所在地)", FATAL,
                    List.of("仅限本市企业", "仅限本地企业", "限本省企业参加",
                            "外地企业不得参加", "非本地企业不得", "注册地须在本市",
                            "注册地须在本地", "须为本地注册企业", "本地注册企业方可"),
                    p()),
            kw("5.3", "强制与本地经营者组成联合体", FATAL,
                    List.of("须与本地企业组成联合体", "与本地区经营主体组成联合体",
                            "须与本市企业联合投标", "外地企业须联合本地企业",
                            "必须与本地企业联合"),
                    p()),
            kw("5.4", "特定证书/行业组织成员身份准入", SERIOUS,
                    List.of("协会会员单位方可", "须为行业协会会员", "特定行业组织成员",
                            "本地区颁发的培训合格证", "本行业组织颁发"),
                    p("forceSuspect", true)),
            kw("5.5", "歧视性评分(业绩区域/产品产地)", FATAL,
                    List.of("本地业绩加分", "业绩在本地的加分", "本地产品加分",
                            "本地产地加分", "产地为本地的加分", "本省产品加分",
                            "外地业绩不计分", "外地产品扣分"),
                    p()),
            kw("5.6", "歧视性评分(所有制/规模/注册地)", FATAL,
                    List.of("国有企业加分", "民营企业扣分", "本地注册加分",
                            "注册地在本地加分", "所有制形式加分", "注册资金较高者加分",
                            "市场占有率较高者加分", "联合体成员为本地企业加分"),
                    p()),
            kw("5.7", "负面清单外审批/备案准入", SERIOUS,
                    List.of("投标前须备案", "备案后方可参加投标", "须取得备案证明方可",
                            "入围备案后方可", "经审批后方可参加投标",
                            "须取得行政许可后方可参加"),
                    p("forceSuspect", true)),
            kw("5.8", "保证金歧视(额外种类/指定保函机构)", SERIOUS,
                    List.of("指定银行开具保函", "指定机构开具保函", "特定机构开具保函",
                            "缴纳诚信保证金", "缴纳廉政保证金", "缴纳投标诚信金"),
                    p()),
            kw("5.9", "差别化收费/优惠(本地减免外地加收)", SERIOUS,
                    List.of("本地企业免缴", "本地企业减免", "本地供应商减免",
                            "外地企业加倍缴纳", "外地企业加收", "外地供应商加收",
                            "本地企业优惠价"),
                    p()),
            kw("5.10", "文件获取渠道与特定人员到场限制", SERIOUS,
                    List.of("法定代表人须到场领取", "法定代表人亲自到场报名",
                            "项目负责人须到场领取招标文件", "技术负责人须到场获取",
                            "仅限现场报名", "不提供电子招标文件",
                            "投标环节须提供原件"),
                    p("forceSuspect", true)),
            kw("5.11", "抽签摇号定标/限定投标人数量（抽签摇号）", FATAL,
                    List.of("抽签确定中标", "摇号确定中标", "抓阄确定",
                            "抽签确定合格投标人", "摇号确定合格投标人"),
                    p()),
            kwCp("5.11#2", "5.11", "抽签摇号定标/限定投标人数量（数量上限）", FATAL,
                    List.of("限定投标人数量", "投标人数量不得超过", "入围投标人不超过"),
                    p("forceSuspect", true)),

            // ---------- numeric（9 条，15 个判定点） ----------
            num("1.1.2#1", "1.1.2", "资本/营收门槛与规模不匹配（注册资本）", FATAL, ThresholdKind.EXPERIENCE,
                    p("numeratorField", FieldNames.REGISTERED_CAPITAL_REQUIREMENT,
                            "denominatorField", DocumentFacts.BUDGET_AMOUNT,
                            "maxRatioToBase", bd("0.10"))),
            num("1.1.2#2", "1.1.2", "资本/营收门槛与规模不匹配（营收）", FATAL, ThresholdKind.EXPERIENCE,
                    p("numeratorField", FieldNames.REVENUE_REQUIREMENT,
                            "denominatorField", DocumentFacts.BUDGET_AMOUNT,
                            "maxRatioToBase", bd("2.00"))),
            num("1.1.2#3", "1.1.2", "资本/营收门槛与规模不匹配（资产总额门槛）", FATAL, ThresholdKind.EXPERIENCE,
                    p("valueField", FieldNames.ASSET_TOTAL_REQUIREMENT_FLAG, "maxValue", bd("0"))),
            num("1.1.8#1", "1.1.8", "审计报告年限过长", GENERAL, ThresholdKind.EXPERIENCE,
                    p("valueField", FieldNames.AUDIT_REPORT_YEARS,
                            "maxValue", bd("3"), "unitLabel", "年")),
            num("1.6.1#1", "1.6.1", "投标保证金超上限", FATAL, ThresholdKind.LEGAL,
                    p("ratioField", DocumentFacts.GUARANTEE_RATIO, "maxRatio", bd("0.02"),
                            "amountField", DocumentFacts.GUARANTEE_AMOUNT, "maxAmount", bd("800000"))),
            num("1.6.3#1", "1.6.3", "质保金超比例", SERIOUS, ThresholdKind.LEGAL,
                    p("valueField", FieldNames.QUALITY_BOND_RATIO,
                            "maxValue", bd("0.03"), "percentValue", true)),
            comp("1.6.3#2", "1.6.3", "质保金退还期限未约定", SERIOUS, ThresholdKind.LEGAL,
                    "质保金退还约定",
                    List.of("质保金退还", "质量保证金退还", "质保金返还", "保证金退还期限",
                            // #75：23份回测7份原文有间隔表述仍报缺失（疑似误报），补正则同义词；
                            // 投标保证金退还不在此列，不冒充质保金约定
                            "regex:质保金[^。；;\\n]{0,40}(退还|返还|支付)",
                            "regex:(质保期满|服务期满)[^。；;\\n]{0,40}(退还|返还|支付|无息)",
                            "regex:质量保证金[^。；;\\n]{0,40}(退还|返还|支付)",
                            "regex:质保尾款[^。；;\\n]{0,30}(支付|退还|返还)"),
                    List.of()),
            num("1.6.4#1", "1.6.4", "违规收取履约保证金（比例）", GENERAL, ThresholdKind.LEGAL,
                    p("valueField", FieldNames.PERFORMANCE_BOND_RATIO,
                            "maxValue", bd("0.10"), "percentValue", true)),
            num("1.6.4#2", "1.6.4", "违规收取履约保证金（重复收取）", GENERAL, ThresholdKind.LEGAL,
                    p("valueField", FieldNames.PERFORMANCE_BOND_DUPLICATE_FLAG, "maxValue", bd("0"))),
            num("3.4.1#1", "3.4.1", "最高限价超预算", FATAL, ThresholdKind.EXPERIENCE,
                    p("numeratorField", FieldNames.CEILING_PRICE,
                            "denominatorField", DocumentFacts.BUDGET_AMOUNT,
                            "maxRatioToBase", bd("1.00"),
                            "warnMinRatioToBase", bd("0.90"), "warnMaxRatioToBase", bd("0.95"))),
            num("3.4.4#1", "3.4.4", "业绩要求与规模不匹配", GENERAL, ThresholdKind.EXPERIENCE,
                    p("numeratorField", FieldNames.PERFORMANCE_AMOUNT_REQUIREMENT,
                            "denominatorField", DocumentFacts.BUDGET_AMOUNT,
                            "minRatioToBase", bd("0.50"), "maxRatioToBase", bd("2.00"))),
            num("4.2.3#1", "4.2.3", "付款条件苛刻（账期）", SERIOUS, ThresholdKind.EXPERIENCE,
                    p("valueField", FieldNames.PAYMENT_PERIOD_DAYS,
                            "maxValue", bd("180"), "unitLabel", "天")),
            num("4.2.3#2", "4.2.3", "付款条件苛刻（预付款）", SERIOUS, ThresholdKind.EXPERIENCE,
                    p("valueField", FieldNames.PREPAYMENT_RATIO,
                            "minValue", bd("0.10"), "percentValue", true)),
            num("4.3.4#1", "4.3.4", "付款节点前轻后重（验收后付款）", GENERAL, ThresholdKind.EXPERIENCE,
                    p("valueField", FieldNames.POST_ACCEPTANCE_PAYMENT_RATIO,
                            "minValue", bd("0.70"), "percentValue", true)),
            num("4.3.4#2", "4.3.4", "付款节点前轻后重（尾款）", GENERAL, ThresholdKind.EXPERIENCE,
                    p("valueField", FieldNames.RETENTION_PAYMENT_RATIO,
                            "maxValue", bd("0.30"), "percentValue", true)),

            // ---------- date_interval（9 条，10 个判定点） ----------
            date("1.5.1#1", "1.5.1", "依法必须招标等标期不足", FATAL, ThresholdKind.LEGAL,
                    p("startField", DocumentFacts.PUBLISH_DATE, "endField", DocumentFacts.BID_DEADLINE,
                            "statedDaysField", DocumentFacts.STATED_BID_DAYS, "minDays", bd("20"))),
            date("1.5.1#2", "1.5.1", "资格预审文件发售期不足", FATAL, ThresholdKind.LEGAL,
                    p("statedOnly", true, "statedDaysField", FieldNames.PREQUAL_SALE_DAYS,
                            "minDays", bd("5"))),
            date("1.5.2#1", "1.5.2", "非强制招标等标期不足", FATAL, ThresholdKind.LEGAL,
                    p("startField", FieldNames.FILE_SALE_END_DATE, "endField", DocumentFacts.BID_DEADLINE,
                            "minDays", bd("3"))),
            date("1.5.3#1", "1.5.3", "临近截止修改未顺延", FATAL, ThresholdKind.LEGAL,
                    p("startField", FieldNames.AMENDMENT_DATE, "endField", FieldNames.NEW_BID_DEADLINE,
                            "minDays", bd("15"), "forceSuspect", true)),
            date("1.5.4#1", "1.5.4", "投标有效期不足", SERIOUS, ThresholdKind.EXPERIENCE,
                    p("statedOnly", true, "statedDaysField", FieldNames.BID_VALIDITY_DAYS,
                            "minDays", bd("90"))),
            date("1.5.6#1", "1.5.6", "中标候选人公示期不足", FATAL, ThresholdKind.LEGAL,
                    p("startField", FieldNames.PUBLICITY_START_DATE, "endField", FieldNames.PUBLICITY_END_DATE,
                            "statedDaysField", FieldNames.PUBLICITY_DAYS,
                            "minDays", bd("3"), "altMinDays", bd("1"),
                            "conditionField", FieldNames.MANDATORY_BIDDING,
                            "strictValues", List.of("是", "true", "依法必须招标"))),
            date("1.5.7#1", "1.5.7", "合同签订超期", SERIOUS, ThresholdKind.LEGAL,
                    p("startField", FieldNames.AWARD_NOTICE_DATE, "endField", FieldNames.CONTRACT_SIGNING_DATE,
                            "statedDaysField", FieldNames.CONTRACT_SIGNING_DAYS, "maxDays", bd("30"))),
            date("1.5.8#1", "1.5.8", "询比价/谈判公告期不足", FATAL, ThresholdKind.LEGAL,
                    p("startField", FieldNames.ANNOUNCEMENT_DATE, "endField", FieldNames.REGISTRATION_DEADLINE,
                            "minDays", bd("3"), "altMinDays", bd("1"),
                            "conditionField", FieldNames.PROCUREMENT_METHOD,
                            "strictValues", List.of("询比价", "询价"))),
            date("3.1.1#1", "3.1.1", "公告晚于文件获取", FATAL, ThresholdKind.LEGAL,
                    p("startField", FieldNames.ANNOUNCEMENT_DATE,
                            "endField", FieldNames.FILE_ACQUISITION_START_DATE, "minDays", bd("0"))),
            date("3.1.3#1", "3.1.3", "答疑后修正期不足", SERIOUS, ThresholdKind.EXPERIENCE,
                    p("startField", FieldNames.CLARIFICATION_DEADLINE, "endField", DocumentFacts.BID_DEADLINE,
                            "minDays", bd("7"))),

            // ---------- score_arith（5 条） ----------
            score("1.3.3#1", "1.3.3", "主观分过高无细则", SERIOUS, ThresholdKind.EXPERIENCE,
                    p("mode", "subjective_ratio", "subjectiveField", FieldNames.SUBJECTIVE_SCORE_RATIO,
                            "maxRatio", bd("0.40"),
                            "detailWords", List.of("评分细则", "量化评分", "评分标准表", "每档", "档次分值"))),
            score("1.3.4#1", "1.3.4", "扣分超满分/倒扣无上限", SERIOUS, ThresholdKind.LEGAL,
                    p("mode", "deduction_cap", "deductionField", FieldNames.DEDUCTION_MAX,
                            "fullScoreField", FieldNames.DEDUCTION_ITEM_FULL_SCORE)),
            score("1.3.5#1", "1.3.5", "评分细则与标准表矛盾（子项和）", GENERAL, ThresholdKind.LEGAL,
                    p("mode", "subitems", "itemsPrefix", FieldNames.SCORE_SUBITEM_PREFIX,
                            "expectedField", FieldNames.SCORE_ITEM_FULL_SCORE)),
            score("3.2.1#1", "3.2.1", "总分不等于100", FATAL, ThresholdKind.LEGAL,
                    p("mode", "total", "totalField", DocumentFacts.SCORE_TOTAL,
                            "expectedTotal", bd("100"))),
            score("3.2.2#1", "3.2.2", "权重和不等于100%", FATAL, ThresholdKind.LEGAL,
                    p("mode", "weights", "itemsPrefix", FieldNames.WEIGHT_ITEM_PREFIX)),

            // ---------- cross_field（2 条） ----------
            cross("1.3.8#1", "1.3.8", "资格条件兼作评分因素", SERIOUS, ThresholdKind.LEGAL,
                    p("mode", "set_intersection", "leftField", FieldNames.QUALIFICATION_ITEMS,
                            "rightField", FieldNames.SCORING_ITEMS)),
            cross("3.1.4#1", "3.1.4", "截止与开标不同时", FATAL, ThresholdKind.LEGAL,
                    p("mode", "datetime_equality", "leftField", FieldNames.BID_DEADLINE_AT,
                            "rightField", FieldNames.BID_OPENING_AT)),

            // ---------- completeness（22 条） ----------
            compGroups("1.1.10#1", "1.1.10", "关联关系无回避机制", SERIOUS, ThresholdKind.LEGAL,
                    "关联关系回避机制",
                    List.of(List.of("关联关系", "关联供应商", "关联企业"),
                            List.of("回避", "关联声明", "利益冲突声明")),
                    List.of()),
            comp("1.2.7#1", "1.2.7", "未落实绿色节能要求", SUGGESTION, ThresholdKind.EXPERIENCE,
                    "绿色节能要求",
                    List.of("绿色节能", "节能产品优先", "优先采购节能", "环保加分", "绿色采购"),
                    List.of()),
            comp("2.1#1", "2.1", "要素缺失-采购公告/邀请书", FATAL, ThresholdKind.NONE,
                    "采购公告/邀请书",
                    List.of("采购公告", "招标公告", "询价公告", "处置公告", "竞价公告",
                            "邀请书", "投标邀请", "采购邀请", "询价邀请"),
                    EXCEPT_DIRECT),
            comp("2.2#1", "2.2", "要素缺失-报价/投标人须知", FATAL, ThresholdKind.NONE,
                    "报价/投标人须知",
                    List.of("投标人须知", "报价须知", "供应商须知", "投标须知",
                            "询价须知", "响应人须知", "竞买人须知"),
                    EXCEPT_DIRECT),
            comp("2.3#1", "2.3", "要素缺失-资格/资信证明文件格式", FATAL, ThresholdKind.NONE,
                    "资格/资信证明文件格式",
                    List.of("资格证明文件", "资信证明", "资格审查资料", "资格文件格式", "资格证明"),
                    EXCEPT_DIRECT),
            comp("2.4#1", "2.4", "要素缺失-技术规格书/需求描述", FATAL, ThresholdKind.NONE,
                    "技术规格书/需求描述",
                    List.of("技术规格书", "需求描述", "采购需求", "技术要求", "规格参数",
                            "需求清单", "采购清单", "技术参数", "服务需求", "处置标的", "标的清单"),
                    List.of()),
            comp("2.5#1", "2.5", "要素缺失-评标/评审办法", FATAL, ThresholdKind.NONE,
                    "评标/评审办法",
                    List.of("评标办法", "评审办法", "评标方法", "评审标准", "评分办法",
                            "评审方法", "评标程序", "评审程序", "定标原则", "成交原则"),
                    List.of("招标", "竞价", "询比价", "谈判磋商")),
            comp("2.6#1", "2.6", "要素缺失-合同条款(主要)", FATAL, ThresholdKind.NONE,
                    "合同条款(主要)",
                    List.of("合同条款及格式", "合同条款", "合同主要条款", "主要合同条款",
                            "拟签订合同", "拟签订的合同", "拟签合同", "合同文本", "合同格式",
                            "合同草案", "合同范本", "合同样本", "合同协议书", "协议条款",
                            "合同签订", "签订合同", "章 合同", "章合同"),
                    List.of()),
            comp("2.7#1", "2.7", "要素缺失-报价/投标文件格式模板", SERIOUS, ThresholdKind.NONE,
                    "报价/投标文件格式模板",
                    List.of("投标文件格式", "报价文件格式", "响应文件格式", "文件格式模板",
                            "投标文件组成", "响应文件组成", "报价文件组成"),
                    EXCEPT_DIRECT),
            comp("2.8#1", "2.8", "要素缺失-报价要求说明", SERIOUS, ThresholdKind.NONE,
                    "报价要求说明",
                    List.of("报价要求", "报价说明", "报价方式", "投标报价", "报价表",
                            "报价一览表", "开标一览表", "报价清单", "分项报价", "报价汇总",
                            "报价文件", "报价的编制", "报价编制", "商务报价", "章 报价"),
                    EXCEPT_DIRECT),
            comp("2.9#1", "2.9", "要素缺失-保证金缴纳说明", SERIOUS, ThresholdKind.NONE,
                    "保证金缴纳说明",
                    List.of("保证金缴纳", "保证金提交", "投标保证金", "保证金说明",
                            "保证金的缴纳", "保证金交纳", "缴纳保证金", "交纳保证金"),
                    EXCEPT_DIRECT),
            comp("2.10#1", "2.10", "采购文件会签审批记录（轨迹核对提示）", SUGGESTION, ThresholdKind.NONE,
                    "采购文件会签审批记录",
                    List.of("会签", "审批记录", "签批记录", "审批表"),
                    List.of()),
            comp("2.11#1", "2.11", "要素缺失-供应商质疑投诉渠道", GENERAL, ThresholdKind.NONE,
                    "供应商质疑投诉渠道",
                    List.of("质疑投诉", "投诉渠道", "招标文件异议", "开标异议", "异议处理",
                            "提出异议", "异议提出", "异议的提出", "质疑的提出",
                            "质疑与投诉", "异议和投诉", "质疑", "投诉", "异议"),
                    EXCEPT_DIRECT),
            comp("2.13#1", "2.13", "要素缺失-报价/投标有效期", SERIOUS, ThresholdKind.NONE,
                    "报价/投标有效期",
                    List.of("投标有效期", "报价有效期", "响应有效期"),
                    EXCEPT_DIRECT),
            comp("2.14#1", "2.14", "要素缺失-报价/投标无效情形", SERIOUS, ThresholdKind.NONE,
                    "报价/投标无效情形",
                    List.of("投标无效", "无效投标", "否决投标", "废标情形", "无效情形",
                            "将被否决", "作废标处理", "按废标处理", "废标处理",
                            "投标将被拒绝", "将被拒绝", "拒绝其投标", "否决其投标",
                            "视为无效投标", "按无效投标处理", "作无效处理",
                            "报价无效", "响应无效", "无效响应"),
                    EXCEPT_DIRECT),
            comp("2.15#1", "2.15", "要素缺失-采购方式适用说明", SERIOUS, ThresholdKind.NONE,
                    "采购方式适用说明",
                    List.of("采购方式适用说明", "采用单一来源", "采用竞争性谈判",
                            "采用竞争性磋商", "直接采购理由"),
                    List.of("谈判磋商", "单一来源", "直接采购")),
            comp("2.16#1", "2.16", "要素缺失-最高限价说明", FATAL, ThresholdKind.NONE,
                    "最高限价说明",
                    List.of("最高限价", "最高投标限价", "限价说明", "最高响应限价",
                            "最高报价限价", "最高控制价", "预算限价"),
                    EXCEPT_DIRECT),
            compGroups("2.17#1", "2.17", "要素缺失-廉洁纪律/回避声明", SERIOUS, ThresholdKind.NONE,
                    "廉洁纪律/回避声明",
                    List.of(List.of("廉洁"),
                            List.of("回避声明", "回避承诺", "利益冲突声明")),
                    List.of()),
            comp("2.18#1", "2.18", "要素缺失-绿色节能采购要求", SUGGESTION, ThresholdKind.NONE,
                    "绿色节能采购要求",
                    List.of("绿色节能", "节能产品", "绿色采购", "环保要求", "节能环保"),
                    List.of()),
            comp("3.1.6#1", "3.1.6", "质保期起算不明确", GENERAL, ThresholdKind.NONE,
                    "质保期起算节点",
                    List.of("质保期自", "保修期自", "质保期起算",
                            "验收合格之日起计算质保", "交付之日起计算质保"),
                    List.of()),
            comp("4.3.5#1", "4.3.5", "知识产权归属不明", SERIOUS, ThresholdKind.NONE,
                    "知识产权归属约定",
                    List.of("知识产权归属", "知识产权", "著作权归属"),
                    List.of()),
            comp("4.4.6#1", "4.4.6", "异常低价无认定标准", SERIOUS, ThresholdKind.NONE,
                    "异常低价认定标准",
                    List.of("异常低价"),
                    List.of()));

    // ---------- 构建辅助 ----------

    private static BigDecimal bd(String v) {
        return new BigDecimal(v);
    }

    private static Map<String, Object> p(Object... kv) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            map.put((String) kv[i], kv[i + 1]);
        }
        return Map.copyOf(map);
    }

    private static RuleCheckpoint kw(String ruleId, String name, String risk,
            List<String> words, Map<String, Object> extra) {
        return kwCp(ruleId + "#1", ruleId, name, risk, words, extra);
    }

    /** 多判定点 keyword（如 5.11 抽签硬判 + 数量上限降疑似分开编码）。 */
    private static RuleCheckpoint kwCp(String checkpointId, String ruleId, String name, String risk,
            List<String> words, Map<String, Object> extra) {
        Map<String, Object> params = new LinkedHashMap<>(extra);
        params.put("words", words);
        params.putIfAbsent("textField", FieldNames.DOCUMENT_TEXT);
        return new RuleCheckpoint(checkpointId, ruleId, name, risk,
                ExecutorType.KEYWORD, ThresholdKind.LEGAL, Map.copyOf(params));
    }

    private static RuleCheckpoint num(String checkpointId, String ruleId, String name, String risk,
            ThresholdKind kind, Map<String, Object> params) {
        return new RuleCheckpoint(checkpointId, ruleId, name, risk,
                ExecutorType.NUMERIC, kind, params);
    }

    private static RuleCheckpoint date(String checkpointId, String ruleId, String name, String risk,
            ThresholdKind kind, Map<String, Object> params) {
        return new RuleCheckpoint(checkpointId, ruleId, name, risk,
                ExecutorType.DATE_INTERVAL, kind, params);
    }

    private static RuleCheckpoint score(String checkpointId, String ruleId, String name, String risk,
            ThresholdKind kind, Map<String, Object> params) {
        return new RuleCheckpoint(checkpointId, ruleId, name, risk,
                ExecutorType.SCORE_ARITH, kind, params);
    }

    private static RuleCheckpoint cross(String checkpointId, String ruleId, String name, String risk,
            ThresholdKind kind, Map<String, Object> params) {
        return new RuleCheckpoint(checkpointId, ruleId, name, risk,
                ExecutorType.CROSS_FIELD, kind, params);
    }

    private static RuleCheckpoint comp(String checkpointId, String ruleId, String name, String risk,
            ThresholdKind kind, String element, List<String> synonyms, List<String> applicable) {
        return new RuleCheckpoint(checkpointId, ruleId, name, risk,
                ExecutorType.COMPLETENESS, kind,
                p("elementName", element, "synonyms", synonyms,
                        "textField", FieldNames.DOCUMENT_TEXT, "applicableMethods", applicable));
    }

    private static RuleCheckpoint compGroups(String checkpointId, String ruleId, String name, String risk,
            ThresholdKind kind, String element, List<List<String>> groups, List<String> applicable) {
        return new RuleCheckpoint(checkpointId, ruleId, name, risk,
                ExecutorType.COMPLETENESS, kind,
                p("elementName", element, "synonymGroups", groups,
                        "textField", FieldNames.DOCUMENT_TEXT, "applicableMethods", applicable));
    }
}
