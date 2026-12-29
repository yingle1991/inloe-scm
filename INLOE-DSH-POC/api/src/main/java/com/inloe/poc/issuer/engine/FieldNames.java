package com.inloe.poc.issuer.engine;

/**
 * 判定点依赖的字段名契约（engine 侧定义，facts 抽取层按此落字段）。
 * 字段未抽取时依赖它的判定点记 UNJUDGED，不硬判（dev-plan §3.2）。
 * 文本类字段 valueText 载全文/章节文本；数值类 valueNum；日期类 valueDate；
 * 标志类以数值 0/1 表示（1=存在该要求/情形）。
 */
public final class FieldNames {

    private FieldNames() {
    }

    /** 全文文本（章节以【章节名】或「第X章 …」标题行分隔时 keyword 可做章节定位）。 */
    public static final String DOCUMENT_TEXT = "document_text";
    /** 采购方式：招标/竞价/询比价/谈判磋商/单一来源/直接采购（可带前缀如公开招标）。 */
    public static final String PROCUREMENT_METHOD = "procurement_method";
    /** 是否依法必须招标：是/否（或 true/false）。 */
    public static final String MANDATORY_BIDDING = "mandatory_bidding";

    // 资格门槛（numeric）
    public static final String REGISTERED_CAPITAL_REQUIREMENT = "registered_capital_requirement";
    public static final String REVENUE_REQUIREMENT = "revenue_requirement";
    public static final String ASSET_TOTAL_REQUIREMENT_FLAG = "asset_total_requirement_flag";
    public static final String AUDIT_REPORT_YEARS = "audit_report_years";
    public static final String PERFORMANCE_AMOUNT_REQUIREMENT = "performance_amount_requirement";

    // 保证金/限价/付款（numeric）
    public static final String QUALITY_BOND_RATIO = "quality_bond_ratio";
    public static final String PERFORMANCE_BOND_RATIO = "performance_bond_ratio";
    public static final String PERFORMANCE_BOND_DUPLICATE_FLAG = "performance_bond_duplicate_flag";
    public static final String CEILING_PRICE = "ceiling_price";
    public static final String PAYMENT_PERIOD_DAYS = "payment_period_days";
    public static final String PREPAYMENT_RATIO = "prepayment_ratio";
    public static final String POST_ACCEPTANCE_PAYMENT_RATIO = "post_acceptance_payment_ratio";
    public static final String RETENTION_PAYMENT_RATIO = "retention_payment_ratio";

    // 日期（date_interval）
    public static final String PREQUAL_SALE_DAYS = "prequal_sale_days";
    public static final String FILE_SALE_END_DATE = "file_sale_end_date";
    public static final String AMENDMENT_DATE = "amendment_date";
    public static final String NEW_BID_DEADLINE = "new_bid_deadline";
    public static final String BID_VALIDITY_DAYS = "bid_validity_days";
    public static final String PUBLICITY_START_DATE = "publicity_start_date";
    public static final String PUBLICITY_END_DATE = "publicity_end_date";
    public static final String PUBLICITY_DAYS = "publicity_days";
    public static final String AWARD_NOTICE_DATE = "award_notice_date";
    public static final String CONTRACT_SIGNING_DATE = "contract_signing_date";
    public static final String CONTRACT_SIGNING_DAYS = "contract_signing_days";
    public static final String ANNOUNCEMENT_DATE = "announcement_date";
    public static final String REGISTRATION_DEADLINE = "registration_deadline";
    public static final String FILE_ACQUISITION_START_DATE = "file_acquisition_start_date";
    public static final String CLARIFICATION_DEADLINE = "clarification_deadline";

    // 评分（score_arith）
    public static final String SUBJECTIVE_SCORE_RATIO = "subjective_score_ratio";
    public static final String DEDUCTION_MAX = "deduction_max";
    public static final String DEDUCTION_ITEM_FULL_SCORE = "deduction_item_full_score";
    /** 子项分值前缀：score_subitem:<子项名>。 */
    public static final String SCORE_SUBITEM_PREFIX = "score_subitem:";
    public static final String SCORE_ITEM_FULL_SCORE = "score_item_full_score";
    /** 权重前缀：weight_item:<大项名>，小数（0.3）或百分数（30）均可。 */
    public static final String WEIGHT_ITEM_PREFIX = "weight_item:";

    // 跨字段（cross_field）
    /** 资格条件项集，顿号/逗号/分号/换行分隔。 */
    public static final String QUALIFICATION_ITEMS = "qualification_items";
    /** 评分加分项集，分隔同上。 */
    public static final String SCORING_ITEMS = "scoring_items";
    /** 投标截止时刻 ISO 文本（2026-01-30T09:30 或 2026-01-30 09:30）。 */
    public static final String BID_DEADLINE_AT = "bid_deadline_at";
    /** 开标时刻 ISO 文本，格式同上。 */
    public static final String BID_OPENING_AT = "bid_opening_at";
}
