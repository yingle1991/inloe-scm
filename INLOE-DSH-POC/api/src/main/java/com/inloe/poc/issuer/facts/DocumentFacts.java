package com.inloe.poc.issuer.facts;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 一轮审查的字段抽取快照（run 级）。抽不到的字段不猜：
 * 依赖它的规则记「未判定（字段缺失）」进覆盖声明（dev-plan §3.2）。
 */
public final class DocumentFacts {

    public static final String BUDGET_AMOUNT = "budget_amount";
    public static final String GUARANTEE_AMOUNT = "guarantee_amount";
    public static final String GUARANTEE_RATIO = "guarantee_ratio";
    public static final String PUBLISH_DATE = "publish_date";
    public static final String BID_DEADLINE = "bid_deadline";
    public static final String STATED_BID_DAYS = "stated_bid_days";
    public static final String SCORE_TOTAL = "score_total";
    public static final String SCORE_ITEM_PREFIX = "score_item:";
    /** W2 新增（只加不改旧名，engine 侧按需引用）。 */
    public static final String OPEN_BID_DATE = "open_bid_date";
    public static final String PUBLICITY_START_DATE = "publicity_start_date";
    public static final String PUBLICITY_END_DATE = "publicity_end_date";
    public static final String PUBLICITY_DAYS = "publicity_days";
    public static final String REGISTERED_CAPITAL_MIN = "registered_capital_requirement";
    public static final String REVENUE_MIN = "revenue_requirement";
    public static final String PROJECT_DURATION_DAYS = "project_duration_days";
    public static final String PAYMENT_TERM_DAYS = "payment_period_days";
    /** 付款节点比例：payment_ratio:预付款 / 验收款 / 质保金 / 付款（泛称）等，值同 guarantee_ratio 小数形态。 */
    public static final String PAYMENT_RATIO_PREFIX = "payment_ratio:";
    /** engine 契约名（FieldNames）：预付款/验收款/质保金比例与开标时刻文本，与 payment_ratio: 节点图并存。 */
    public static final String PREPAYMENT_RATIO = "prepayment_ratio";
    public static final String POST_ACCEPTANCE_PAYMENT_RATIO = "post_acceptance_payment_ratio";
    public static final String RETENTION_PAYMENT_RATIO = "retention_payment_ratio";
    public static final String BID_OPENING_AT = "bid_opening_at";
    /** #75 字段补齐：与 FieldNames 契约同名，抽取层直接落契约字段。 */
    public static final String QUALITY_BOND_RATIO = "quality_bond_ratio";
    public static final String PERFORMANCE_BOND_RATIO = "performance_bond_ratio";
    public static final String CEILING_PRICE = "ceiling_price";
    public static final String ASSET_TOTAL_REQUIREMENT_FLAG = "asset_total_requirement_flag";
    public static final String AUDIT_REPORT_YEARS = "audit_report_years";
    public static final String BID_VALIDITY_DAYS = "bid_validity_days";
    public static final String PREQUAL_SALE_DAYS = "prequal_sale_days";
    public static final String CONTRACT_SIGNING_DAYS = "contract_signing_days";
    public static final String ANNOUNCEMENT_DATE = "announcement_date";
    public static final String REGISTRATION_DEADLINE = "registration_deadline";
    public static final String FILE_ACQUISITION_START_DATE = "file_acquisition_start_date";
    public static final String FILE_SALE_END_DATE = "file_sale_end_date";
    public static final String CLARIFICATION_DEADLINE = "clarification_deadline";
    public static final String AMENDMENT_DATE = "amendment_date";
    public static final String NEW_BID_DEADLINE = "new_bid_deadline";
    public static final String AWARD_NOTICE_DATE = "award_notice_date";
    public static final String CONTRACT_SIGNING_DATE = "contract_signing_date";
    public static final String BID_DEADLINE_AT = "bid_deadline_at";
    public static final String PROCUREMENT_METHOD = "procurement_method";
    public static final String MANDATORY_BIDDING = "mandatory_bidding";
    /** 大小写金额不一致标记：case_mismatch:<金额字段名>，值 1，原字段置信度已降至 0.50。 */
    public static final String CASE_MISMATCH_PREFIX = "case_mismatch:";

    private final Map<String, FactValue> facts = new LinkedHashMap<>();

    public void put(FactValue fact) {
        facts.put(fact.fieldName(), fact);
    }

    /** 元数据路为一等事实：经办填报值覆盖抽取值，交叉不一致另由 cross_field 规则报。 */
    public void putMetadata(FactValue fact) {
        facts.put(fact.fieldName(), fact);
    }

    public Optional<FactValue> get(String fieldName) {
        return Optional.ofNullable(facts.get(fieldName));
    }

    public Map<String, FactValue> all() {
        return Map.copyOf(facts);
    }

    public Optional<BigDecimal> num(String fieldName) {
        return get(fieldName).map(FactValue::valueNum);
    }

    public Optional<LocalDate> date(String fieldName) {
        return get(fieldName).map(FactValue::valueDate);
    }

    public Optional<BigDecimal> budgetAmount() {
        return num(BUDGET_AMOUNT);
    }

    public Optional<BigDecimal> guaranteeAmount() {
        return num(GUARANTEE_AMOUNT);
    }

    /** 比例小数形态：0.02 = 2%。 */
    public Optional<BigDecimal> guaranteeRatio() {
        return num(GUARANTEE_RATIO);
    }

    public Optional<LocalDate> publishDate() {
        return date(PUBLISH_DATE);
    }

    public Optional<LocalDate> bidDeadline() {
        return date(BID_DEADLINE);
    }

    public Optional<BigDecimal> statedBidDays() {
        return num(STATED_BID_DAYS);
    }

    public Optional<BigDecimal> scoreTotal() {
        return num(SCORE_TOTAL);
    }

    public Optional<LocalDate> openBidDate() {
        return date(OPEN_BID_DATE);
    }

    public Optional<LocalDate> publicityStartDate() {
        return date(PUBLICITY_START_DATE);
    }

    public Optional<LocalDate> publicityEndDate() {
        return date(PUBLICITY_END_DATE);
    }

    public Optional<BigDecimal> publicityDays() {
        return num(PUBLICITY_DAYS);
    }

    public Optional<BigDecimal> registeredCapitalMin() {
        return num(REGISTERED_CAPITAL_MIN);
    }

    public Optional<BigDecimal> revenueMin() {
        return num(REVENUE_MIN);
    }

    public Optional<BigDecimal> projectDurationDays() {
        return num(PROJECT_DURATION_DAYS);
    }

    public Optional<BigDecimal> paymentTermDays() {
        return num(PAYMENT_TERM_DAYS);
    }

    /** 付款节点比例（节点名→比例小数），如 {预付款=0.30, 验收款=0.60, 质保金=0.10}。 */
    public Map<String, BigDecimal> paymentRatios() {
        Map<String, BigDecimal> ratios = new LinkedHashMap<>();
        facts.forEach((k, v) -> {
            if (k.startsWith(PAYMENT_RATIO_PREFIX) && v.valueNum() != null) {
                ratios.put(k.substring(PAYMENT_RATIO_PREFIX.length()), v.valueNum());
            }
        });
        return ratios;
    }

    /** 该金额字段是否存在大小写不一致（抽取时已降置信，此标记供 cross_field 规则引用）。 */
    public boolean hasCaseMismatch(String amountField) {
        return facts.containsKey(CASE_MISMATCH_PREFIX + amountField);
    }

    /** 评分大项分值（价格分/技术分/…），注意大项含子项时防重复计（样本回归守）。 */
    public Map<String, BigDecimal> scoreItems() {
        Map<String, BigDecimal> items = new LinkedHashMap<>();
        facts.forEach((k, v) -> {
            if (k.startsWith(SCORE_ITEM_PREFIX) && v.valueNum() != null) {
                items.put(k.substring(SCORE_ITEM_PREFIX.length()), v.valueNum());
            }
        });
        return items;
    }
}
