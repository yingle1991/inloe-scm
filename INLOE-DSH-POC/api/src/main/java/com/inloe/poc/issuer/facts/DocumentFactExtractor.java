package com.inloe.poc.issuer.facts;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 字段抽取规则路（W1 spike + W2 补齐，dev-plan §3.2）。
 *
 * <p>W2 新增：中文大写金额（捌拾万元整）、表格/前附表优先定位、开标/公示日期、
 * 注册资本/营收门槛、付款节点比例、工期/账期天数、大小写金额不一致降置信。
 *
 * <p>定位策略：两遍抽取。第一遍只看「表格文本」——含 |/制表符的行，以及
 * 「前附表」标题之后到下一章标题之前的行——置信度 0.95；第二遍看全文正文
 * 补缺，置信度 0.90。已抽到的字段不被正文覆盖（前附表为准，实务口径）。
 * 真实 bid_block 的 block seq/locator 尚未接入，表格判定是文本启发式（见边界）。
 *
 * <p>置信度分级：表格 0.95 &gt; 正文显式 0.90 &gt; 正文仅大写金额 0.85 &gt;
 * 推断（百分制/月折天）0.75 &gt; 派生（金额÷预算、开标日代截止日）0.70 &gt;
 * 大小写不一致 0.50（值取大写，另落 case_mismatch:&lt;字段&gt; 标记）。
 * 抽不到不猜。
 *
 * <p>2026-12-29 真实样本回测修复：①总分只认评标总分表述或商务+技术分部合计，
 * 「满分X分」是分项满分不冒充总分，抽不到不填（记未判定）；②付款比例与紧邻
 * 节点名词绑定，含选择其一/得X分/评分的选项菜单整段跳过；③相邻比例防串位：
 * 间隔中出现其他付款节点即拒绝该绑定，「A与B比例分别为x和y」按序配对。
 */
public final class DocumentFactExtractor {

    private static final double CONF_TABLE = 0.95;
    private static final double CONF_EXPLICIT = 0.9;
    private static final double CONF_CN_ONLY = 0.85;
    private static final double CONF_INFERRED = 0.75;
    private static final double CONF_DERIVED = 0.7;
    private static final double CONF_MISMATCH = 0.5;

    private static final String AMOUNT = "([0-9][0-9,]*(?:\\.[0-9]+)?)\\s*(亿元|万元|元)";
    /** 中文大写/小写金额：数字位+拾佰仟万亿，以元/圆（可带角分整）或万/亿收尾。 */
    private static final String CN_DIGITS = "零壹贰叁肆伍陆柒捌玖一二两三四五六七八九";
    /** 元/圆收尾优先且贪婪（防「壹亿贰仟万元」在首个亿处截断）；无元时以万/亿收尾。 */
    private static final String CN_AMOUNT =
            "([" + CN_DIGITS + "][" + CN_DIGITS + "拾佰仟万亿十百]*[元圆](?:["
                    + CN_DIGITS + "角分整]{0,6})?"
                    + "|[" + CN_DIGITS + "][" + CN_DIGITS + "拾佰仟十百]*[万亿])";
    private static final String DATE =
            "(\\d{4})\\s*(?:年|[-/.])\\s*(\\d{1,2})\\s*(?:月|[-/.])\\s*(\\d{1,2})\\s*日?";
    private static final String NEAR = "[^。；;\\n]{0,30}?";
    /** 预算语境不跨「保证金」，防「保证金为项目预算的1.5%，金额60万」误抽成预算。 */
    private static final String NEAR_NO_GUARANTEE = "(?:(?!保证金)[^。；;\\n]){0,30}?";
    private static final String CN_NUM = "[一二两三四五六七八九十百]+";

    private static final String BUDGET_KW = "(?:预算金额|最高限价|项目预算|估算价|招标控制价|预算价)";
    private static final String GUARANTEE_KW = "(?:投标保证金|保证金)";
    private static final String CAPITAL_KW = "(?:注册资本|实缴资本)";
    private static final String REVENUE_KW = "(?:营业收入|年营业额|营业额|营收)";

    private static final Pattern GUARANTEE_RATIO_PCT = Pattern.compile(
            GUARANTEE_KW + NEAR + "([0-9]+(?:\\.[0-9]+)?)\\s*%");
    private static final Pattern GUARANTEE_RATIO_CN = Pattern.compile(
            GUARANTEE_KW + NEAR + "百分之(" + CN_NUM + "(?:点[" + CN_DIGITS + "]+)?)");
    private static final Pattern PUBLISH_DATE = Pattern.compile(
            "(?:公告发布|发布日期|发售|获取招标文件|招标文件获取)" + NEAR + DATE);
    private static final Pattern BID_DEADLINE = Pattern.compile(
            "(?:投标截止|递交投标文件截止|投标文件递交|截止时间)" + NEAR + DATE);
    private static final Pattern OPEN_BID_DATE = Pattern.compile(
            "(?:开标时间|开标日期|开标)" + NEAR + DATE);
    private static final Pattern PUBLICITY_RANGE = Pattern.compile(
            "(?:公示)" + NEAR + DATE + "\\s*(?:至|到|-|—|~)\\s*" + DATE);
    private static final Pattern PUBLICITY_START = Pattern.compile(
            "(?:公示开始|公示期自|公示时间|公示日期|公示)" + NEAR + DATE);
    /** 不用 NEAR：防「公示期为2026年3月20日至…24日」把日期尾巴误抽成天数。 */
    private static final Pattern PUBLICITY_DAYS = Pattern.compile(
            "公示(?:期|时间)?\\s*(?:不少于|不低于|为)?\\s*([0-9]+|" + CN_NUM + ")\\s*(?:个)?(?:工作日|日|天)");
    private static final Pattern STATED_BID_DAYS = Pattern.compile(
            "(?:等标期|编制投标文件|投标文件编制)" + NEAR
                    + "(?:不少于|不低于|为)?\\s*([0-9]+|" + CN_NUM + ")\\s*(?:日|天)");
    /**
     * 评标总分显式表述。裸「满分X分」不在此列：那是分项满分（如价格分基准价满分60分），
     * 冒充总分是回测阻断级误报；只有综合评分/评标/评分满分这类总分语境才认，
     * 且匹配前紧邻分项名词（价格评分满分、商务部分总分）时拒绝，见 validScoreTotalMatch。
     */
    private static final Pattern SCORE_TOTAL_EXPLICIT = Pattern.compile(
            "(?:综合评分总分|评标总分|评分总分|综合总分|总评分|总满分|总分"
                    + "|综合评分满分|评标办法满分|评标满分|评分满分)"
                    + "([^。；;\\n]{0,12}?)([0-9]+(?:\\.[0-9]+)?)\\s*分");
    private static final Pattern SCORE_HUNDRED = Pattern.compile("百分制");
    /** 商务/技术分部（顶层划分）：商务部分75分、技术标25分等，合计为总分。 */
    private static final Pattern SCORE_SECTION = Pattern.compile(
            "(商务部分|商务标|技术条款评分|技术部分|技术标|技术评分)"
                    + "([^。；;\\n]{0,24}?)([0-9]+(?:\\.[0-9]+)?)\\s*分");
    /** 分部配对表述：商务部分和技术部分分别为75分和25分，按序 zip。 */
    private static final Pattern SCORE_SECTION_RESPECTIVELY = Pattern.compile(
            "((?:商务|技术)(?:部分|标|分)?(?:\\s*[、,，/与和及]\\s*(?:商务|技术)(?:部分|标|分)?)+)"
                    + "\\s*(?:的)?\\s*(?:分值|得分)?\\s*分别\\s*[为占是：:]*\\s*"
                    + "([0-9]+(?:\\.[0-9]+)?\\s*分"
                    + "(?:\\s*[、,，/与和及]\\s*[0-9]+(?:\\.[0-9]+)?\\s*分)+)");
    /** 裸分部表述（商务75分，技术25分）：仅同句且无其他评分项时认，见 findScorePartition。 */
    private static final Pattern SCORE_BARE_SECTION = Pattern.compile(
            "(商务|技术)(?:分)?([^。；;\\n]{0,12}?)([0-9]+(?:\\.[0-9]+)?)\\s*分");
    private static final Pattern SCORE_ITEM = Pattern.compile(
            "(价格分|报价分|技术分|商务分|服务分|业绩分|信誉分)"
                    + "([^。；;\\n]{0,24}?)([0-9]+(?:\\.[0-9]+)?)\\s*分");
    /** 付款节点名词（长名在前，防预付款被预付截断）。 */
    private static final String PAYMENT_NODE_ALT =
            "(?:预付款|首付款|进度款|到货款|验收款|结算款|质保金|尾款|预付)";
    private static final String[] PAYMENT_NODES =
            {"预付款", "首付款", "进度款", "到货款", "验收款", "结算款", "质保金", "尾款", "预付"};
    /** 比例 token：65% 或百分之六十五（捕获组：1=阿拉伯数，2=中文数）。 */
    private static final String PAYMENT_RATIO_TOKEN =
            "(?:([0-9]+(?:\\.[0-9]+)?)\\s*%|百分之(" + CN_NUM + "(?:点[" + CN_DIGITS + "]+)?))";
    private static final String PAYMENT_RATIO_TOKEN_NC =
            "(?:[0-9]+(?:\\.[0-9]+)?\\s*%|百分之(?:" + CN_NUM + "(?:点[" + CN_DIGITS + "]+)?))";
    /** 正向绑定：节点名词 + 紧邻间隔 + 比例，间隔合法性见 validPaymentGap。 */
    private static final Pattern PAYMENT_NODE_FORWARD = Pattern.compile(
            "(" + PAYMENT_NODE_ALT + ")([^。；;\\n]{0,30}?)" + PAYMENT_RATIO_TOKEN);
    /** 反向绑定：「90%为验收款」「10%作为质保金」，连接词只许紧邻的为/作为/是/即/的。 */
    private static final Pattern PAYMENT_NODE_REVERSE = Pattern.compile(
            PAYMENT_RATIO_TOKEN + "\\s*(?:为|作为|是|即|：|:|的)?\\s*(" + PAYMENT_NODE_ALT + ")");
    /** 分别配对：「质保金与验收款比例分别为10%和90%」按序 zip，防相邻串位。 */
    private static final Pattern PAYMENT_RESPECTIVELY = Pattern.compile(
            "(" + PAYMENT_NODE_ALT + "(?:\\s*[、,，/与和及]\\s*" + PAYMENT_NODE_ALT + ")+)"
                    + "\\s*(?:的)?\\s*(?:比例|占比)?\\s*分别\\s*[为占是：:]*\\s*"
                    + "(" + PAYMENT_RATIO_TOKEN_NC
                    + "(?:\\s*[、,，/与和及]\\s*" + PAYMENT_RATIO_TOKEN_NC + ")+)");
    private static final Pattern PAYMENT_NODE_FINDER = Pattern.compile(PAYMENT_NODE_ALT);
    private static final Pattern PAYMENT_RATIO_FINDER = Pattern.compile(PAYMENT_RATIO_TOKEN_NC);
    /**
     * 付款方式评分选项菜单标记：含任一标记的整句（。；换行分隔）不抽付款比例。
     * 菜单里的比例是投标人可选档位对应得分，不是合同实际条款。
     */
    private static final Pattern PAYMENT_MENU_MARKER = Pattern.compile(
            "选择其一|任选其一|任选|择一|三选一|二选一|四选一|五选一|选其一"
                    + "|选择[^。；;\\n]{0,8}付款|付款[^。；;\\n]{0,8}选择"
                    + "|得\\s*[0-9]+(?:\\.[0-9]+)?\\s*分|得分|评分"
                    + "|对应\\s*[0-9]+(?:\\.[0-9]+)?\\s*分|满分\\s*[0-9]+(?:\\.[0-9]+)?\\s*分"
                    + "|%\\s*[（(]\\s*[0-9]+(?:\\.[0-9]+)?\\s*分");
    /** 节点清单紧邻前缀（验收款、质保金…）：清单后的第一个比例归属不明，正向绑定拒绝。 */
    private static final Pattern PAYMENT_LIST_PREFIX = Pattern.compile(
            PAYMENT_NODE_ALT + "\\s*[、和与及]\\s*$");
    private static final Pattern SCORE_LIST_PREFIX = Pattern.compile(
            "(?:价格分|报价分|技术分|商务分|服务分|业绩分|信誉分|商务部分|技术部分|商务|技术)"
                    + "\\s*[、和与及]\\s*$");
    /** 泛称付款比例：「支付合同价款的30%」「付款比例为30%」，只在无节点比例时落 payment_ratio:付款。 */
    private static final Pattern PAYMENT_GENERIC_PCT = Pattern.compile(
            "(?:付款比例|支付[^。；;\\n]{0,12}?的|付[^。；;\\n]{0,8}?的)"
                    + "([^。；;\\n]{0,30}?)([0-9]+(?:\\.[0-9]+)?)\\s*%");
    private static final Pattern DURATION = Pattern.compile(
            "(?:工期|交付期|交货期|建设周期|服务期|履约期限|合同期限)" + NEAR
                    + "(?:为|不超过|不长于|不多于|≤)?\\s*([0-9]+|" + CN_NUM + ")\\s*(日历天|工作日|天|日|个月|月|年)");
    private static final Pattern PAYMENT_TERM_KW = Pattern.compile(
            "(?:账期|付款期限|付款周期)" + NEAR
                    + "(?:为|不超过|不长于|≤)?\\s*([0-9]+|" + CN_NUM + ")\\s*(?:个)?(?:工作日|天|日)");
    private static final Pattern PAYMENT_TERM_AFTER = Pattern.compile(
            "(?:验收|交付|到货|开票|结算|签收)后\\s*([0-9]+|" + CN_NUM + ")\\s*(?:个)?(?:工作日|天|日)"
                    + "[^。；;\\n]{0,6}?(?:付款|支付|付清)");

    // ---- #75 字段补齐模式（23份回测：未判定最大头是契约字段抽取层未落） ----
    private static final Pattern BID_VALIDITY = Pattern.compile(
            "(?:投标|报价|响应)有效期\\s*(?:为|不少于|不低于)?\\s*([0-9]+|"
                    + CN_NUM + ")\\s*(?:日历天|天|日)");
    private static final Pattern AUDIT_YEARS = Pattern.compile(
            "近\\s*([0-9]+|" + CN_NUM + ")\\s*年[^。；;\\n]{0,25}?(?:审计报告|财务审计报告)");
    private static final Pattern CONTRACT_SIGNING_DAYS = Pattern.compile(
            "(?:中标通知书发出|收到中标通知书|中标通知书发出后|成交通知书发出)"
                    + "[^。；;\\n]{0,30}?([0-9]+|" + CN_NUM + ")\\s*(?:个)?(?:自然日|工作日|日|天)"
                    + "[^。；;\\n]{0,25}?(?:签订|签约)");
    private static final Pattern PREQUAL_SALE_DAYS = Pattern.compile(
            "资格预审文件[^。；;\\n]{0,25}?(?:发售期|获取时间|发售)"
                    + "[^。；;\\n]{0,15}?([0-9]+|" + CN_NUM + ")\\s*(?:日|天)");
    private static final Pattern PERFORMANCE_BOND_RATIO = Pattern.compile(
            "履约保证金[^。；;\\n]{0,30}?" + PAYMENT_RATIO_TOKEN);
    private static final Pattern PERFORMANCE_BOND_RATIO_REV = Pattern.compile(
            PAYMENT_RATIO_TOKEN + "\\s*(?:为|作为|是)?\\s*履约保证金");
    private static final Pattern ASSET_REQUIREMENT = Pattern.compile(
            "资产总额[^。；;\\n]{0,25}?(?:不低于|不少于|达到|须|要求)");
    private static final Pattern PROCUREMENT_METHOD = Pattern.compile(
            "采购方式\\s*[:：]?\\s*(公开招标|邀请招标|竞争性谈判|竞争性磋商|询比价|询价|单一来源|直接采购|竞价|招标)");
    private static final String TIME = "\\s*(\\d{1,2})\\s*[:：时]\\s*(\\d{1,2})?\\s*分?";
    private static final Pattern BID_DEADLINE_AT = Pattern.compile(
            "(?:投标截止|递交投标文件截止|投标文件递交|截止时间)" + NEAR + DATE + TIME);
    private static final Pattern OPEN_BID_AT = Pattern.compile(
            "(?:开标时间|开标日期|开标)" + NEAR + DATE + TIME);

    public DocumentFacts extract(List<String> blocks) {
        return extract(String.join("\n", blocks));
    }

    public DocumentFacts extract(String text) {
        DocumentFacts facts = new DocumentFacts();
        if (text == null || text.isBlank()) {
            return facts;
        }
        String tableText = tableText(text);
        // 全文先判分部划分/付款菜单：表格遍只看表格行，可能只看到价格分子项或菜单档位，
        // 看不到正文里的商务+技术分部或菜单标记，先抽会把子项/档位锁死（putIfAbsent）。
        // 这两种情形下表格遍跳过评分/付款，正文遍看全文再抽（置信度让位于正确性）。
        boolean fullHasPartition = findScorePartition(text) != null;
        boolean fullHasPaymentMenu = hasPaymentMenu(text);
        if (!tableText.isBlank()) {
            extractAll(tableText, CONF_TABLE, "【前附表/表格】", facts,
                    true, fullHasPartition, fullHasPaymentMenu);
        }
        extractAll(text, CONF_EXPLICIT, "", facts,
                false, fullHasPartition, fullHasPaymentMenu);
        deriveGuaranteeRatio(facts);
        deriveDeadlineFromOpenBid(facts);
        return facts;
    }

    /**
     * 表格文本 = 表格行（| 或制表符）+ 前附表章节行（「前附表」起、下一章标题止）。
     * 保持原行序与换行，证据片段可回指。
     */
    static String tableText(String text) {
        List<String> kept = new ArrayList<>();
        boolean inAppendix = false;
        for (String line : text.split("\n", -1)) {
            String t = line.trim();
            if (t.contains("前附表")) {
                inAppendix = true;
            } else if (inAppendix && t.matches("^第[一二三四五六七八九十百]+章.*")) {
                inAppendix = false;
            }
            if (inAppendix || line.contains("|") || line.contains("\t")) {
                kept.add(line);
            }
        }
        return String.join("\n", kept);
    }

    private void extractAll(String text, double conf, String tag, DocumentFacts facts,
            boolean tablePass, boolean fullHasPartition, boolean fullHasPaymentMenu) {
        extractAmount(text, BUDGET_KW, NEAR_NO_GUARANTEE, DocumentFacts.BUDGET_AMOUNT, conf, tag, facts);
        extractAmount(text, GUARANTEE_KW, NEAR, DocumentFacts.GUARANTEE_AMOUNT, conf, tag, facts);
        extractAmount(text, CAPITAL_KW, NEAR, DocumentFacts.REGISTERED_CAPITAL_MIN, conf, tag, facts);
        extractAmount(text, REVENUE_KW, NEAR, DocumentFacts.REVENUE_MIN, conf, tag, facts);
        extractGuaranteeRatio(text, conf, tag, facts);
        extractDate(text, PUBLISH_DATE, DocumentFacts.PUBLISH_DATE, conf, tag, facts);
        extractDate(text, BID_DEADLINE, DocumentFacts.BID_DEADLINE, conf, tag, facts);
        extractDate(text, OPEN_BID_DATE, DocumentFacts.OPEN_BID_DATE, conf, tag, facts);
        facts.openBidDate().ifPresent(date -> putIfAbsent(facts, new FactValue(
                DocumentFacts.BID_OPENING_AT, date.toString(), null, date, "datetime",
                facts.get(DocumentFacts.OPEN_BID_DATE).orElseThrow().confidence(), "rule",
                facts.get(DocumentFacts.OPEN_BID_DATE).orElseThrow().evidenceQuote())));
        extractPublicity(text, conf, tag, facts);
        extractDays(text, STATED_BID_DAYS, DocumentFacts.STATED_BID_DAYS, conf, tag, facts);
        extractScore(text, conf, tag, facts, tablePass, fullHasPartition);
        extractPaymentRatios(text, conf, tag, facts, tablePass, fullHasPaymentMenu);
        extractDuration(text, conf, tag, facts);
        extractPaymentTerm(text, conf, tag, facts);
        extractContractFields(text, conf, tag, facts);
    }

    private static void putIfAbsent(DocumentFacts facts, FactValue fact) {
        if (facts.get(fact.fieldName()).isEmpty()) {
            facts.put(fact);
        }
    }

    /**
     * 金额抽取：阿拉伯与中文大写双路。两者都在且一致→正常置信；
     * 不一致→值取大写（法律惯例大写为准）、置信 0.50、落 case_mismatch 标记；
     * 仅大写→置信封顶 0.85（表格内大写仍 0.95）。
     */
    private void extractAmount(String text, String keyword, String near, String field,
            double conf, String tag, DocumentFacts facts) {
        if (facts.get(field).isPresent()) {
            // 表格遍已定值；正文遍只做大小写交叉核对
            crossCheckCase(text, keyword, near, field, facts);
            return;
        }
        BigDecimal arabic = null;
        String arabicQuote = null;
        Matcher am = Pattern.compile(keyword + near + AMOUNT).matcher(text);
        if (am.find()) {
            arabic = toYuan(am.group(1), am.group(2));
            arabicQuote = am.group();
        }
        BigDecimal cn = null;
        String cnQuote = null;
        Matcher cm = Pattern.compile(keyword + near + CN_AMOUNT).matcher(text);
        while (cm.find()) {
            cn = chineseAmount(cm.group(1));
            if (cn != null && cn.signum() > 0) {
                cnQuote = cm.group();
                break;
            }
            cn = null;
        }
        if (arabic == null && cn == null) {
            return;
        }
        if (arabic != null && cn != null && arabic.compareTo(cn) != 0) {
            facts.put(FactValue.num(field, cn, "CNY", CONF_MISMATCH, "rule",
                    tag + quote(cnQuote) + "（大小写不一致：小写" + arabic.toPlainString()
                            + "元≠大写" + cn.toPlainString() + "元，暂取大写待核）"));
            putMismatchFlag(facts, field, arabic, cn);
        } else if (arabic != null) {
            String note = cn != null ? "（大小写一致）" : "";
            facts.put(FactValue.num(field, arabic, "CNY", conf, "rule",
                    tag + quote(arabicQuote) + note));
        } else {
            double c = Math.min(conf, conf >= CONF_TABLE ? CONF_TABLE : CONF_CN_ONLY);
            facts.put(FactValue.num(field, cn, "CNY", c, "rule",
                    tag + quote(cnQuote) + "（中文大写金额）"));
        }
    }

    /** 已定值字段的跨遍大小写核对：正文大写与既定值不一致则降置信并标记，不改值。 */
    private void crossCheckCase(String text, String keyword, String near, String field,
            DocumentFacts facts) {
        FactValue existing = facts.get(field).orElseThrow();
        if (existing.valueNum() == null || existing.confidence() <= CONF_MISMATCH
                || facts.hasCaseMismatch(field)) {
            return;
        }
        Matcher cm = Pattern.compile(keyword + near + CN_AMOUNT).matcher(text);
        while (cm.find()) {
            BigDecimal cn = chineseAmount(cm.group(1));
            if (cn != null && cn.signum() > 0 && cn.compareTo(existing.valueNum()) != 0) {
                facts.put(FactValue.num(field, existing.valueNum(), existing.unit(),
                        CONF_MISMATCH, existing.sourceKind(),
                        existing.evidenceQuote() + "（大小写不一致：正文大写" + cn.toPlainString()
                                + "元≠既定值" + existing.valueNum().toPlainString() + "元，待核）"));
                putMismatchFlag(facts, field, existing.valueNum(), cn);
                return;
            }
        }
    }

    private void putMismatchFlag(DocumentFacts facts, String field, BigDecimal a, BigDecimal b) {
        putIfAbsent(facts, FactValue.num(DocumentFacts.CASE_MISMATCH_PREFIX + field,
                BigDecimal.ONE, "flag", CONF_EXPLICIT, "rule",
                "大小写金额不一致：" + a.toPlainString() + "元 vs " + b.toPlainString() + "元"));
    }

    private void extractGuaranteeRatio(String text, double conf, String tag, DocumentFacts facts) {
        if (facts.guaranteeRatio().isPresent()) {
            return;
        }
        Matcher pct = GUARANTEE_RATIO_PCT.matcher(text);
        if (pct.find()) {
            BigDecimal ratio = new BigDecimal(pct.group(1)).movePointLeft(2);
            facts.put(FactValue.num(DocumentFacts.GUARANTEE_RATIO, ratio, "ratio",
                    conf, "rule", tag + quote(pct.group())));
            return;
        }
        Matcher cn = GUARANTEE_RATIO_CN.matcher(text);
        if (cn.find()) {
            Double v = chineseNumber(cn.group(1));
            if (v != null) {
                BigDecimal ratio = BigDecimal.valueOf(v).movePointLeft(2);
                facts.put(FactValue.num(DocumentFacts.GUARANTEE_RATIO, ratio, "ratio",
                        conf, "rule", tag + quote(cn.group())));
            }
        }
    }

    /** 无显式比例但有金额+预算时派生，置信度降级（判定结果随之 suspect）。 */
    private void deriveGuaranteeRatio(DocumentFacts facts) {
        if (facts.guaranteeRatio().isPresent()) {
            return;
        }
        facts.guaranteeAmount().ifPresent(amount -> facts.budgetAmount().ifPresent(budget -> {
            if (budget.signum() > 0) {
                BigDecimal ratio = amount.divide(budget, 6, RoundingMode.HALF_UP);
                facts.put(FactValue.num(DocumentFacts.GUARANTEE_RATIO, ratio, "ratio",
                        CONF_DERIVED, "rule",
                        "派生：保证金金额÷预算=" + amount.toPlainString() + "÷" + budget.toPlainString()));
            }
        }));
    }

    /** 只有开标时间、无投标截止时，开标日代截止日（派生降级，实务多同刻）。 */
    private void deriveDeadlineFromOpenBid(DocumentFacts facts) {
        if (facts.bidDeadline().isEmpty() && facts.openBidDate().isPresent()) {
            facts.put(FactValue.date(DocumentFacts.BID_DEADLINE, facts.openBidDate().get(),
                    CONF_DERIVED, "rule", "派生：无投标截止时间，以开标日期代之"));
        }
    }

    private void extractDate(String text, Pattern pattern, String field,
            double conf, String tag, DocumentFacts facts) {
        if (facts.get(field).isPresent()) {
            return;
        }
        Matcher m = pattern.matcher(text);
        while (m.find()) {
            LocalDate date = parseDate(m, 1);
            if (date != null) {
                facts.put(FactValue.date(field, date, conf, "rule", tag + quote(m.group())));
                return;
            }
        }
    }

    private void extractPublicity(String text, double conf, String tag, DocumentFacts facts) {
        if (facts.publicityStartDate().isEmpty()) {
            Matcher range = PUBLICITY_RANGE.matcher(text);
            if (range.find()) {
                LocalDate start = parseDate(range, 1);
                LocalDate end = parseDate(range, 4);
                if (start != null) {
                    facts.put(FactValue.date(DocumentFacts.PUBLICITY_START_DATE, start,
                            conf, "rule", tag + quote(range.group())));
                }
                if (end != null && facts.publicityEndDate().isEmpty()) {
                    facts.put(FactValue.date(DocumentFacts.PUBLICITY_END_DATE, end,
                            conf, "rule", tag + quote(range.group())));
                }
            } else {
                extractDate(text, PUBLICITY_START, DocumentFacts.PUBLICITY_START_DATE,
                        conf, tag, facts);
            }
        }
        extractDays(text, PUBLICITY_DAYS, DocumentFacts.PUBLICITY_DAYS, conf, tag, facts);
    }

    private void extractDays(String text, Pattern pattern, String field,
            double conf, String tag, DocumentFacts facts) {
        if (facts.get(field).isPresent()) {
            return;
        }
        Matcher m = pattern.matcher(text);
        if (m.find()) {
            Double v = numberOrChinese(m.group(1));
            if (v != null) {
                facts.put(FactValue.num(field, BigDecimal.valueOf(v), "days",
                        conf, "rule", tag + quote(m.group())));
            }
        }
    }

    private record Span(int start, int end) {
    }

    private record ScorePartition(BigDecimal business, BigDecimal technical, String evidence) {
    }

    private record ScoreTotalMatch(BigDecimal value, String evidence) {
    }

    private record PaymentCandidate(String node, BigDecimal ratio, int start,
            int ratioStart, int ratioEnd, String evidence) {
    }

    /**
     * 评分抽取（回测修复）：总分只认①评标总分显式表述 ②商务+技术分部合计
     * ③百分制推断；裸「满分X分」是分项满分，永不作总分，抽不到不填记未判定。
     * 有分部划分时大项只落商务分/技术分，价格分等子项不再落 score_item，
     * 防大项+子项重复计导致合计误报。显式总分优先于分部合计：两者不一致时
     * 保留原文总分，让算术规则报不一致，而不是用合计掩盖。
     */
    private void extractScore(String text, double conf, String tag, DocumentFacts facts,
            boolean tablePass, boolean fullHasPartition) {
        if (tablePass && fullHasPartition) {
            return;
        }
        ScorePartition partition = findScorePartition(text);
        if (facts.scoreTotal().isEmpty()) {
            ScoreTotalMatch explicit = findExplicitScoreTotal(text);
            if (explicit != null) {
                facts.put(FactValue.num(DocumentFacts.SCORE_TOTAL, explicit.value(),
                        "score", conf, "rule", tag + explicit.evidence()));
            } else if (partition != null) {
                facts.put(FactValue.num(DocumentFacts.SCORE_TOTAL,
                        partition.business().add(partition.technical()), "score",
                        Math.min(conf, CONF_INFERRED), "rule",
                        tag + partition.evidence() + "（商务+技术分部合计）"));
            } else if (findSingleSectionHundred(text) != null) {
                facts.put(FactValue.num(DocumentFacts.SCORE_TOTAL,
                        new BigDecimal("100"), "score", Math.min(conf, CONF_INFERRED),
                        "rule", tag + findSingleSectionHundred(text)
                                + "（单一评分大项满分100推断总分）"));
            } else {
                Matcher hundred = SCORE_HUNDRED.matcher(text);
                if (hundred.find()) {
                    facts.put(FactValue.num(DocumentFacts.SCORE_TOTAL,
                            new BigDecimal("100"), "score", CONF_INFERRED, "rule",
                            tag + quote(hundred.group()) + "（百分制推断总分100）"));
                }
            }
        }
        if (partition != null) {
            putIfAbsent(facts, FactValue.num(DocumentFacts.SCORE_ITEM_PREFIX + "商务分",
                    partition.business(), "score", conf, "rule",
                    tag + partition.evidence() + "（分部）"));
            putIfAbsent(facts, FactValue.num(DocumentFacts.SCORE_ITEM_PREFIX + "技术分",
                    partition.technical(), "score", conf, "rule",
                    tag + partition.evidence() + "（分部）"));
            return;
        }
        Matcher item = SCORE_ITEM.matcher(text);
        int pos = 0;
        while (pos < text.length()) {
            item.region(pos, text.length());
            if (!item.find()) {
                break;
            }
            if (!validScoreGap(item.group(2))
                    || precededByList(text, item.start(), SCORE_LIST_PREFIX)) {
                pos = item.start() + 1;
                continue;
            }
            putIfAbsent(facts, FactValue.num(DocumentFacts.SCORE_ITEM_PREFIX + item.group(1),
                    new BigDecimal(item.group(3)), "score", conf, "rule",
                    tag + quote(item.group())));
            pos = item.end();
        }
    }

    /** 显式总分：间隔须干净，且匹配前不紧邻分项/分部名词（商务部分总分75、价格评分满分60不认）。 */
    private static ScoreTotalMatch findExplicitScoreTotal(String text) {
        Matcher m = SCORE_TOTAL_EXPLICIT.matcher(text);
        int pos = 0;
        while (pos < text.length()) {
            m.region(pos, text.length());
            if (!m.find()) {
                return null;
            }
            String before = text.substring(Math.max(0, m.start() - 12), m.start())
                    .trim().replaceAll("[的之]$", "");
            boolean itemPrefix = endsWithAny(before,
                    "商务部分", "技术部分", "商务标", "技术标",
                    "价格分", "报价分", "技术分", "商务分", "服务分", "业绩分", "信誉分",
                    "价格", "报价", "商务", "技术", "服务", "业绩", "信誉",
                    "本项", "该项", "单项", "分项", "此项", "各项");
            if (!itemPrefix && validScoreGap(m.group(1))) {
                return new ScoreTotalMatch(new BigDecimal(m.group(2)), quote(m.group()));
            }
            pos = m.start() + 1;
        }
        return null;
    }

    /**
     * 商务+技术分部：强表述（商务部分/技术标）跨句收集首个值；裸表述（商务75分，
     * 技术25分）只在同句且句中无价格/报价等其他评分项时认，防把三项清单的
     * 前两项误合计成总分。间隔含其他评分名词（如商务部分中价格分60分）拒绝绑定。
     */
    private static ScorePartition findScorePartition(String text) {
        Matcher respectively = SCORE_SECTION_RESPECTIVELY.matcher(text);
        if (respectively.find()) {
            List<String> names = new ArrayList<>();
            Matcher nameFinder = Pattern.compile("商务|技术").matcher(respectively.group(1));
            while (nameFinder.find()) {
                names.add(nameFinder.group());
            }
            List<BigDecimal> values = new ArrayList<>();
            Matcher valueFinder = Pattern.compile("([0-9]+(?:\\.[0-9]+)?)\\s*分")
                    .matcher(respectively.group(2));
            while (valueFinder.find()) {
                values.add(new BigDecimal(valueFinder.group(1)));
            }
            if (names.size() == 2 && values.size() == 2
                    && !names.get(0).equals(names.get(1))) {
                BigDecimal businessValue = "商务".equals(names.get(0))
                        ? values.get(0) : values.get(1);
                BigDecimal technicalValue = "技术".equals(names.get(0))
                        ? values.get(0) : values.get(1);
                return new ScorePartition(businessValue, technicalValue,
                        quote(respectively.group()));
            }
        }
        BigDecimal business = null;
        BigDecimal technical = null;
        String businessEvidence = null;
        String technicalEvidence = null;
        Matcher section = SCORE_SECTION.matcher(text);
        int pos = 0;
        while (pos < text.length() && (business == null || technical == null)) {
            section.region(pos, text.length());
            if (!section.find()) {
                break;
            }
            if (!validScoreGap(section.group(2))
                    || precededByList(text, section.start(), SCORE_LIST_PREFIX)) {
                pos = section.start() + 1;
                continue;
            }
            if (section.group(1).startsWith("商务") && business == null) {
                business = new BigDecimal(section.group(3));
                businessEvidence = section.group();
            } else if (section.group(1).startsWith("技术") && technical == null) {
                technical = new BigDecimal(section.group(3));
                technicalEvidence = section.group();
            }
            pos = section.end();
        }
        if (business != null && technical != null) {
            return new ScorePartition(business, technical,
                    quote(businessEvidence + "；" + technicalEvidence));
        }
        for (Span segment : segments(text)) {
            String sentence = text.substring(segment.start(), segment.end());
            if (containsAny(sentence, "价格", "报价", "服务分", "业绩分", "信誉分", "分别")) {
                continue;
            }
            BigDecimal bareBusiness = null;
            BigDecimal bareTechnical = null;
            Matcher bare = SCORE_BARE_SECTION.matcher(sentence);
            int barePos = 0;
            while (barePos < sentence.length()
                    && (bareBusiness == null || bareTechnical == null)) {
                bare.region(barePos, sentence.length());
                if (!bare.find()) {
                    break;
                }
                if (!validScoreGap(bare.group(2))
                        || precededByList(sentence, bare.start(), SCORE_LIST_PREFIX)) {
                    barePos = bare.start() + 1;
                    continue;
                }
                if ("商务".equals(bare.group(1)) && bareBusiness == null) {
                    bareBusiness = new BigDecimal(bare.group(3));
                } else if ("技术".equals(bare.group(1)) && bareTechnical == null) {
                    bareTechnical = new BigDecimal(bare.group(3));
                }
                barePos = bare.end();
            }
            if (bareBusiness != null && bareTechnical != null) {
                return new ScorePartition(bareBusiness, bareTechnical, quote(sentence));
            }
        }
        return null;
    }

    /**
     * 评分间隔合法性：去掉完整括号注释后，不得含其他评分名词/分别/比例。
     * 「商务部分（含价格分）75分」括号内是注释可认；「商务部分中价格分60分」
     * 间隔裸含价格分，60 是子项分，拒绝绑定到商务分部。
     */
    private static boolean validScoreGap(String gap) {
        String stripped = gap.replaceAll("[（(][^（）()]*[）)]", "");
        return !containsAny(stripped, "价格", "报价", "商务", "技术", "服务", "业绩", "信誉",
                "分别", "%", "百分之", "选择", "得分", "评分");
    }

    /**
     * 付款比例抽取（回测修复）：三路候选按原文位置排序、同一比例 token 只绑一个节点。
     * ①分别配对按序 zip；②正向节点+紧邻比例（间隔含其他节点即拒绝，防串位）；
     * ③反向比例+紧邻节点（90%为验收款）。含选择其一/得X分/评分等标记的整句
     * 是评分选项菜单，整体跳过不抽；分别构造内部也不许正/反向再绑。
     */
    private void extractPaymentRatios(String text, double conf, String tag, DocumentFacts facts,
            boolean tablePass, boolean fullHasPaymentMenu) {
        if (tablePass && fullHasPaymentMenu) {
            return;
        }
        List<Span> menuSpans = paymentMenuSpans(text);
        List<Span> blocked = new ArrayList<>(menuSpans);
        List<PaymentCandidate> candidates = new ArrayList<>();

        Matcher respectively = PAYMENT_RESPECTIVELY.matcher(text);
        while (respectively.find()) {
            blocked.add(new Span(respectively.start(), respectively.end()));
            if (inSpans(menuSpans, respectively.start())) {
                continue;
            }
            List<String> nodes = new ArrayList<>();
            Matcher nodeFinder = PAYMENT_NODE_FINDER.matcher(respectively.group(1));
            while (nodeFinder.find()) {
                nodes.add(normalizeNode(nodeFinder.group()));
            }
            List<PaymentCandidate> paired = new ArrayList<>();
            Matcher ratioFinder = PAYMENT_RATIO_FINDER.matcher(respectively.group(2));
            while (ratioFinder.find() && paired.size() < nodes.size()) {
                BigDecimal ratio = parseRatioToken(ratioFinder.group());
                if (ratio == null) {
                    paired.clear();
                    break;
                }
                paired.add(new PaymentCandidate(nodes.get(paired.size()), ratio,
                        respectively.start(),
                        respectively.start(2) + ratioFinder.start(),
                        respectively.start(2) + ratioFinder.end(),
                        tag + quote(respectively.group()) + "（分别配对）"));
            }
            // 节点数与比例数不一致不猜，整段已 blocked，正/反向也不会再串绑
            Matcher extraRatio = PAYMENT_RATIO_FINDER.matcher(respectively.group(2));
            int ratioCount = 0;
            while (extraRatio.find()) {
                ratioCount++;
            }
            if (paired.size() == nodes.size() && ratioCount == nodes.size()) {
                candidates.addAll(paired);
            }
        }

        Matcher forward = PAYMENT_NODE_FORWARD.matcher(text);
        int pos = 0;
        while (pos < text.length()) {
            forward.region(pos, text.length());
            if (!forward.find()) {
                break;
            }
            String node = normalizeNode(forward.group(1));
            BigDecimal ratio = ratioValue(forward.group(3), forward.group(4));
            if (ratio == null || inSpans(blocked, forward.start())
                    || precededByList(text, forward.start(), PAYMENT_LIST_PREFIX)
                    || !validPaymentGap(node, forward.group(2))) {
                // 拒绝本次绑定，从节点名词后重扫，让间隔里的其他节点有机会绑自己的比例
                pos = forward.start(1) + forward.group(1).length();
                continue;
            }
            int ratioStart = forward.group(3) != null ? forward.start(3) : forward.start(4);
            candidates.add(new PaymentCandidate(node, ratio, forward.start(),
                    ratioStart, forward.end(), tag + quote(forward.group())));
            pos = forward.end();
        }

        Matcher reverse = PAYMENT_NODE_REVERSE.matcher(text);
        pos = 0;
        while (pos < text.length()) {
            reverse.region(pos, text.length());
            if (!reverse.find()) {
                break;
            }
            String node = normalizeNode(reverse.group(3));
            BigDecimal ratio = ratioValue(reverse.group(1), reverse.group(2));
            if (ratio == null || inSpans(blocked, reverse.start())) {
                pos = reverse.start() + 1;
                continue;
            }
            candidates.add(new PaymentCandidate(node, ratio, reverse.start(),
                    reverse.start(), reverse.start(3), tag + quote(reverse.group())));
            pos = reverse.end();
        }

        candidates.sort(Comparator.comparingInt(PaymentCandidate::start)
                .thenComparingInt(PaymentCandidate::ratioStart));
        List<Span> usedRatios = new ArrayList<>();
        for (PaymentCandidate candidate : candidates) {
            Span ratioSpan = new Span(candidate.ratioStart(), candidate.ratioEnd());
            if (overlapsAny(usedRatios, ratioSpan)) {
                continue;
            }
            usedRatios.add(ratioSpan);
            putPaymentNode(facts, candidate.node(), candidate.ratio(), conf, candidate.evidence());
        }

        if (facts.paymentRatios().isEmpty()) {
            Matcher generic = PAYMENT_GENERIC_PCT.matcher(text);
            pos = 0;
            while (pos < text.length()) {
                generic.region(pos, text.length());
                if (!generic.find()) {
                    break;
                }
                boolean hasNode = false;
                for (String node : PAYMENT_NODES) {
                    if (generic.group().contains(node)) {
                        hasNode = true;
                        break;
                    }
                }
                if (hasNode || inSpans(blocked, generic.start())
                        || containsAny(generic.group(1), "%", "百分之", "分别")) {
                    pos = generic.start() + 1;
                    continue;
                }
                facts.put(FactValue.num(DocumentFacts.PAYMENT_RATIO_PREFIX + "付款",
                        new BigDecimal(generic.group(2)).movePointLeft(2), "ratio",
                        CONF_INFERRED, "rule", tag + quote(generic.group()) + "（泛称付款比例）"));
                break;
            }
        }
    }

    /**
     * 正向绑定间隔合法性：含其他付款节点即串位拒绝（验收款…质保金10% 里的 10%
     * 是质保金的）；扣除/剩余后的比例是被扣/剩余部分，除质保金/尾款本身外拒绝。
     */
    private static boolean validPaymentGap(String node, String gap) {
        for (String other : PAYMENT_NODES) {
            if (gap.contains(other)) {
                return false;
            }
        }
        if (containsAny(gap, "%", "百分之", "分别", "选择", "评分", "得分")) {
            return false;
        }
        boolean retentionLike = "质保金".equals(node) || "尾款".equals(node);
        if (!retentionLike && containsAny(gap, "扣除", "扣留", "剩余", "余款")) {
            return false;
        }
        return true;
    }

    private static BigDecimal ratioValue(String pct, String cn) {
        if (pct != null) {
            return new BigDecimal(pct).movePointLeft(2);
        }
        Double v = chineseNumber(cn);
        return v == null ? null : BigDecimal.valueOf(v).movePointLeft(2);
    }

    private static BigDecimal parseRatioToken(String token) {
        String t = token.trim();
        if (t.endsWith("%")) {
            return new BigDecimal(t.substring(0, t.length() - 1).trim()).movePointLeft(2);
        }
        Double v = chineseNumber(t.substring("百分之".length()));
        return v == null ? null : BigDecimal.valueOf(v).movePointLeft(2);
    }

    /** 含菜单标记的整句跨度（。；换行分隔）。 */
    private static List<Span> paymentMenuSpans(String text) {
        List<Span> spans = new ArrayList<>();
        for (Span segment : segments(text)) {
            String sentence = text.substring(segment.start(), segment.end());
            if (PAYMENT_MENU_MARKER.matcher(sentence).find()) {
                spans.add(segment);
            }
        }
        return spans;
    }

    /** 全文是否存在付款评分菜单（标记句中同时有比例与付款语境），决定表格遍是否跳过付款。 */
    private static boolean hasPaymentMenu(String text) {
        for (Span segment : paymentMenuSpans(text)) {
            String sentence = text.substring(segment.start(), segment.end());
            boolean hasRatio = sentence.contains("%") || sentence.contains("百分之");
            boolean hasPaymentContext = containsAny(sentence, "付款", "支付", "比例");
            if (!hasPaymentContext) {
                for (String node : PAYMENT_NODES) {
                    if (sentence.contains(node)) {
                        hasPaymentContext = true;
                        break;
                    }
                }
            }
            if (hasRatio && hasPaymentContext) {
                return true;
            }
        }
        return false;
    }

    private static List<Span> segments(String text) {
        List<Span> spans = new ArrayList<>();
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '。' || c == '；' || c == ';' || c == '\n') {
                spans.add(new Span(start, i + 1));
                start = i + 1;
            }
        }
        if (start < text.length()) {
            spans.add(new Span(start, text.length()));
        }
        return spans;
    }

    private static boolean inSpans(List<Span> spans, int pos) {
        for (Span span : spans) {
            if (pos >= span.start() && pos < span.end()) {
                return true;
            }
        }
        return false;
    }

    private static boolean overlapsAny(List<Span> spans, Span target) {
        for (Span span : spans) {
            if (target.start() < span.end() && span.start() < target.end()) {
                return true;
            }
        }
        return false;
    }

    /** 匹配点紧邻前方是「其他节点+顿号/和/与」清单前缀时，比例/分值归属不明，拒绝绑定。 */
    private static boolean precededByList(String text, int start, Pattern listPrefix) {
        String before = text.substring(Math.max(0, start - 16), start);
        return listPrefix.matcher(before).find();
    }

    private static boolean containsAny(String text, String... needles) {
        for (String needle : needles) {
            if (text.contains(needle)) {
                return true;
            }
        }
        return false;
    }

    private static boolean endsWithAny(String text, String... suffixes) {
        for (String suffix : suffixes) {
            if (text.endsWith(suffix)) {
                return true;
            }
        }
        return false;
    }

    private static String normalizeNode(String node) {
        return "预付".equals(node) ? "预付款" : node;
    }

    /** 节点比例同步落 engine 契约字段（FieldNames），其余节点只进 payment_ratio: 图。 */
    private void putPaymentNode(DocumentFacts facts, String node, BigDecimal ratio,
            double conf, String evidence) {
        putIfAbsent(facts, FactValue.num(DocumentFacts.PAYMENT_RATIO_PREFIX + node,
                ratio, "ratio", conf, "rule", evidence));
        String contractField = switch (node) {
            case "预付款" -> DocumentFacts.PREPAYMENT_RATIO;
            case "验收款" -> DocumentFacts.POST_ACCEPTANCE_PAYMENT_RATIO;
            case "质保金" -> DocumentFacts.RETENTION_PAYMENT_RATIO;
            default -> null;
        };
        if (contractField != null) {
            putIfAbsent(facts, FactValue.num(contractField, ratio, "ratio",
                    conf, "rule", evidence));
        }
        // #75：1.6.3#1 质保金超比例读 quality_bond_ratio，此前抽取只落
        // retention_payment_ratio 致该判定点恒未判定；同值双落契约字段。
        if ("质保金".equals(node)) {
            putIfAbsent(facts, FactValue.num(DocumentFacts.QUALITY_BOND_RATIO, ratio,
                    "ratio", conf, "rule", evidence));
        }
    }

    /** 单一商务/技术大项即100分（如商务部分（100分）无技术分部）推断总分100。 */
    private static String findSingleSectionHundred(String text) {
        Matcher m = SCORE_SECTION.matcher(text);
        String evidence = null;
        int count = 0;
        while (m.find()) {
            if (!validScoreGap(m.group(2))) {
                continue;
            }
            count++;
            if (new BigDecimal(m.group(3)).compareTo(new BigDecimal("100")) == 0) {
                evidence = quote(m.group());
            }
        }
        return count == 1 ? evidence : null;
    }

    /**
     * #75 契约字段补齐：有效期/审计年限/签约天数/预审发售/履约保证金比例/
     * 最高限价/资产门槛标志/关键日期/截止开标时刻/采购方式/依法必须招标。
     * 抽不到不猜（原文无日期/限价时仍记未判定，覆盖声明明示）。
     */
    private void extractContractFields(String text, double conf, String tag, DocumentFacts facts) {
        extractDays(text, BID_VALIDITY, DocumentFacts.BID_VALIDITY_DAYS, conf, tag, facts);
        extractDays(text, AUDIT_YEARS, DocumentFacts.AUDIT_REPORT_YEARS, conf, tag, facts);
        extractDays(text, CONTRACT_SIGNING_DAYS, DocumentFacts.CONTRACT_SIGNING_DAYS, conf, tag, facts);
        extractDays(text, PREQUAL_SALE_DAYS, DocumentFacts.PREQUAL_SALE_DAYS, conf, tag, facts);
        if (facts.get(DocumentFacts.PERFORMANCE_BOND_RATIO).isEmpty()) {
            Matcher fwd = PERFORMANCE_BOND_RATIO.matcher(text);
            Matcher rev = PERFORMANCE_BOND_RATIO_REV.matcher(text);
            BigDecimal ratio = null;
            String evidence = null;
            if (fwd.find()) {
                ratio = ratioValue(fwd.group(1), fwd.group(2));
                evidence = fwd.group();
            } else if (rev.find()) {
                ratio = ratioValue(rev.group(1), rev.group(2));
                evidence = rev.group();
            }
            if (ratio != null) {
                facts.put(FactValue.num(DocumentFacts.PERFORMANCE_BOND_RATIO, ratio,
                        "ratio", conf, "rule", tag + quote(evidence)));
            }
        }
        extractAmount(text, "(?:最高投标限价|最高限价|最高响应限价|最高报价限价)",
                NEAR_NO_GUARANTEE, DocumentFacts.CEILING_PRICE, conf, tag, facts);
        if (facts.get(DocumentFacts.ASSET_TOTAL_REQUIREMENT_FLAG).isEmpty()) {
            Matcher asset = ASSET_REQUIREMENT.matcher(text);
            if (asset.find()) {
                facts.put(FactValue.num(DocumentFacts.ASSET_TOTAL_REQUIREMENT_FLAG,
                        BigDecimal.ONE, "flag", conf, "rule", tag + quote(asset.group())));
            }
        }
        extractDate(text, Pattern.compile("(?:公告日期|招标公告发布|采购公告发布)" + NEAR + DATE),
                DocumentFacts.ANNOUNCEMENT_DATE, conf, tag, facts);
        if (facts.get(DocumentFacts.ANNOUNCEMENT_DATE).isEmpty()
                && facts.publishDate().isPresent()) {
            putIfAbsent(facts, FactValue.date(DocumentFacts.ANNOUNCEMENT_DATE,
                    facts.publishDate().get(), CONF_DERIVED, "rule",
                    "派生：以公告发布日期代公告日期"));
        }
        extractDate(text, Pattern.compile("(?:报名截止|报名时间截止|登记截止)" + NEAR + DATE),
                DocumentFacts.REGISTRATION_DEADLINE, conf, tag, facts);
        extractDate(text, Pattern.compile("(?:获取招标文件|招标文件获取|文件获取|领取招标文件)"
                        + "[^。；;\\n]{0,20}?(?:自|从|开始)?" + NEAR + DATE),
                DocumentFacts.FILE_ACQUISITION_START_DATE, conf, tag, facts);
        extractDate(text, Pattern.compile("(?:发售截止|获取招标文件截止|文件获取截止)" + NEAR + DATE),
                DocumentFacts.FILE_SALE_END_DATE, conf, tag, facts);
        extractDate(text, Pattern.compile("(?:澄清|答疑)[^。；;\\n]{0,20}?截止" + NEAR + DATE),
                DocumentFacts.CLARIFICATION_DEADLINE, conf, tag, facts);
        extractDate(text, Pattern.compile("(?:修改|补遗|更正)[^。；;\\n]{0,20}?(?:通知|公告)?" + NEAR + DATE),
                DocumentFacts.AMENDMENT_DATE, conf, tag, facts);
        extractDate(text, Pattern.compile("(?:顺延至|延期至|新的投标截止|新截止)" + NEAR + DATE),
                DocumentFacts.NEW_BID_DEADLINE, conf, tag, facts);
        extractDate(text, Pattern.compile("中标通知书[^。；;\\n]{0,20}?(?:发出|签发|日期)" + NEAR + DATE),
                DocumentFacts.AWARD_NOTICE_DATE, conf, tag, facts);
        extractDate(text, Pattern.compile("(?:合同签订日期|签订合同日期|签约日期)" + NEAR + DATE),
                DocumentFacts.CONTRACT_SIGNING_DATE, conf, tag, facts);
        extractDateTime(text, BID_DEADLINE_AT, DocumentFacts.BID_DEADLINE_AT, conf, tag, facts);
        extractDateTime(text, OPEN_BID_AT, DocumentFacts.BID_OPENING_AT, conf, tag, facts);
        if (facts.get(DocumentFacts.PROCUREMENT_METHOD).isEmpty()) {
            Matcher method = PROCUREMENT_METHOD.matcher(text);
            if (method.find()) {
                facts.put(new FactValue(DocumentFacts.PROCUREMENT_METHOD, method.group(1),
                        null, null, "text", conf, "rule", tag + quote(method.group())));
            }
        }
        if (facts.get(DocumentFacts.MANDATORY_BIDDING).isEmpty()) {
            if (text.contains("非依法必须招标") || text.contains("不属于依法必须招标")) {
                facts.put(new FactValue(DocumentFacts.MANDATORY_BIDDING, "否",
                        null, null, "text", conf, "rule", tag + "原文载非依法必须招标"));
            } else if (text.contains("依法必须招标")) {
                facts.put(new FactValue(DocumentFacts.MANDATORY_BIDDING, "是",
                        null, null, "text", conf, "rule", tag + "原文载依法必须招标"));
            }
        }
    }

    private void extractDateTime(String text, Pattern pattern, String field,
            double conf, String tag, DocumentFacts facts) {
        if (facts.get(field).isPresent()
                && facts.get(field).get().valueText() != null
                && facts.get(field).get().valueText().contains("T")) {
            return;
        }
        Matcher m = pattern.matcher(text);
        while (m.find()) {
            LocalDate date = parseDate(m, 1);
            if (date == null) {
                continue;
            }
            int hour = Integer.parseInt(m.group(4));
            int minute = m.group(5) == null ? 0 : Integer.parseInt(m.group(5));
            if (hour > 23 || minute > 59) {
                continue;
            }
            String iso = String.format("%sT%02d:%02d", date, hour, minute);
            facts.put(new FactValue(field, iso, null, date, "datetime",
                    conf, "rule", tag + quote(m.group())));
            return;
        }
    }

    /** 工期/交付期：天直接落，月×30、年×365 折算并降置信标注。 */
    private void extractDuration(String text, double conf, String tag, DocumentFacts facts) {
        if (facts.projectDurationDays().isPresent()) {
            return;
        }
        Matcher m = DURATION.matcher(text);
        if (m.find()) {
            Double v = numberOrChinese(m.group(1));
            if (v == null) {
                return;
            }
            String unit = m.group(2);
            double days = switch (unit) {
                case "个月", "月" -> v * 30;
                case "年" -> v * 365;
                default -> v;
            };
            boolean converted = unit.equals("个月") || unit.equals("月") || unit.equals("年");
            facts.put(FactValue.num(DocumentFacts.PROJECT_DURATION_DAYS,
                    BigDecimal.valueOf(days), "days",
                    converted ? Math.min(conf, CONF_INFERRED) : conf, "rule",
                    tag + quote(m.group()) + (converted ? "（按月30天/年365天折算）" : "")));
        }
    }

    private void extractPaymentTerm(String text, double conf, String tag, DocumentFacts facts) {
        if (facts.paymentTermDays().isPresent()) {
            return;
        }
        Matcher kw = PAYMENT_TERM_KW.matcher(text);
        if (kw.find()) {
            Double v = numberOrChinese(kw.group(1));
            if (v != null) {
                facts.put(FactValue.num(DocumentFacts.PAYMENT_TERM_DAYS,
                        BigDecimal.valueOf(v), "days", conf, "rule", tag + quote(kw.group())));
                return;
            }
        }
        Matcher after = PAYMENT_TERM_AFTER.matcher(text);
        if (after.find()) {
            Double v = numberOrChinese(after.group(1));
            if (v != null) {
                facts.put(FactValue.num(DocumentFacts.PAYMENT_TERM_DAYS,
                        BigDecimal.valueOf(v), "days", conf, "rule", tag + quote(after.group())));
            }
        }
    }

    private static LocalDate parseDate(Matcher m, int firstGroup) {
        try {
            return LocalDate.of(
                    Integer.parseInt(m.group(firstGroup)),
                    Integer.parseInt(m.group(firstGroup + 1)),
                    Integer.parseInt(m.group(firstGroup + 2)));
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static BigDecimal toYuan(String number, String unit) {
        BigDecimal v = new BigDecimal(number.replace(",", ""));
        return switch (unit) {
            case "亿元" -> v.movePointRight(8);
            case "万元" -> v.movePointRight(4);
            default -> v;
        };
    }

    private static Double numberOrChinese(String raw) {
        return raw.chars().allMatch(Character::isDigit)
                ? Double.valueOf(raw) : chineseNumber(raw);
    }

    /**
     * 中文金额解析（大写壹拾佰仟万亿圆角分 + 小写一十百千万混排）→ 元。
     * 分节法：万/亿为节权，拾佰仟为节内位权；角/分小数。解析不了返回 null，不猜。
     */
    static BigDecimal chineseAmount(String s) {
        if (s == null || s.isEmpty()) {
            return null;
        }
        String intPart = s;
        BigDecimal frac = BigDecimal.ZERO;
        int yuanIdx = Math.max(s.indexOf('元'), s.indexOf('圆'));
        if (yuanIdx >= 0) {
            intPart = s.substring(0, yuanIdx);
            String tail = s.substring(yuanIdx + 1);
            for (int i = 0; i + 1 < tail.length(); i++) {
                Integer d = digit(tail.charAt(i));
                if (d == null) {
                    continue;
                }
                if (tail.charAt(i + 1) == '角') {
                    frac = frac.add(BigDecimal.valueOf(d).movePointLeft(1));
                } else if (tail.charAt(i + 1) == '分') {
                    frac = frac.add(BigDecimal.valueOf(d).movePointLeft(2));
                }
            }
        }
        if (intPart.isEmpty()) {
            return null;
        }
        long section = 0;
        long current = 0;
        long total = 0;
        boolean seenDigit = false;
        boolean lastWasUnit = false;
        for (char c : intPart.toCharArray()) {
            Integer d = digit(c);
            if (d != null) {
                current = d;
                seenDigit = true;
                lastWasUnit = false;
                continue;
            }
            long small = switch (c) {
                case '拾', '十' -> 10L;
                case '佰', '百' -> 100L;
                case '仟', '千' -> 1000L;
                default -> 0L;
            };
            if (small > 0) {
                section += (current == 0 ? 1 : current) * small;
                current = 0;
                lastWasUnit = true;
                continue;
            }
            if (c == '万' || c == '亿') {
                long weight = c == '万' ? 10_000L : 100_000_000L;
                total += (section + current) * weight;
                section = 0;
                current = 0;
                lastWasUnit = true;
                continue;
            }
            return null;
        }
        if (!seenDigit && !lastWasUnit) {
            return null;
        }
        return BigDecimal.valueOf(total + section + current).add(frac);
    }

    /** 中文数字（个位/十位/百位+小数点），够比例与天数场景。 */
    static Double chineseNumber(String s) {
        if (s == null || s.isEmpty()) {
            return null;
        }
        String[] parts = s.split("点", 2);
        Double intPart = chineseInt(parts[0]);
        if (intPart == null) {
            return null;
        }
        double result = intPart;
        if (parts.length == 2) {
            double frac = 0;
            double scale = 0.1;
            for (char c : parts[1].toCharArray()) {
                Integer d = digit(c);
                if (d == null) {
                    return null;
                }
                frac += d * scale;
                scale /= 10;
            }
            result += frac;
        }
        return result;
    }

    private static Double chineseInt(String s) {
        if (s.isEmpty()) {
            return 0d;
        }
        double result = 0;
        double current = 0;
        boolean seen = false;
        for (char c : s.toCharArray()) {
            Integer d = digit(c);
            if (d != null) {
                current = d;
                seen = true;
            } else if (c == '十') {
                result += (current == 0 ? 1 : current) * 10;
                current = 0;
                seen = true;
            } else if (c == '百') {
                result += (current == 0 ? 1 : current) * 100;
                current = 0;
                seen = true;
            } else {
                return null;
            }
        }
        return seen ? result + current : null;
    }

    private static Integer digit(char c) {
        return switch (c) {
            case '零' -> 0;
            case '一', '壹' -> 1;
            case '二', '两', '贰' -> 2;
            case '三', '叁' -> 3;
            case '四', '肆' -> 4;
            case '五', '伍' -> 5;
            case '六', '陆' -> 6;
            case '七', '柒' -> 7;
            case '八', '捌' -> 8;
            case '九', '玖' -> 9;
            default -> null;
        };
    }

    private static String quote(String matched) {
        String q = matched.replaceAll("\\s+", " ").trim();
        return q.length() > 120 ? q.substring(0, 120) : q;
    }
}
