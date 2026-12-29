package com.inloe.poc.issuer.facts;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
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
    private static final Pattern SCORE_TOTAL = Pattern.compile(
            "(?:总分|满分|综合评分满分)" + NEAR + "([0-9]+(?:\\.[0-9]+)?)\\s*分");
    private static final Pattern SCORE_HUNDRED = Pattern.compile("百分制");
    private static final Pattern SCORE_ITEM = Pattern.compile(
            "(价格分|报价分|技术分|商务分|服务分|业绩分|信誉分)" + NEAR
                    + "([0-9]+(?:\\.[0-9]+)?)\\s*分");
    /** 付款节点比例：预付（款）/进度款/到货款/验收款/结算款/质保金/尾款 + % 或百分之X。 */
    private static final Pattern PAYMENT_NODE_PCT = Pattern.compile(
            "(预付款|预付|首付款|进度款|到货款|验收款|结算款|质保金|尾款)" + NEAR
                    + "([0-9]+(?:\\.[0-9]+)?)\\s*%");
    private static final Pattern PAYMENT_NODE_CN = Pattern.compile(
            "(预付款|预付|首付款|进度款|到货款|验收款|结算款|质保金|尾款)" + NEAR
                    + "百分之(" + CN_NUM + "(?:点[" + CN_DIGITS + "]+)?)");
    /** 泛称付款比例：「支付合同价款的30%」「付款比例为30%」，只在无节点比例时落 payment_ratio:付款。 */
    private static final Pattern PAYMENT_GENERIC_PCT = Pattern.compile(
            "(?:付款比例|支付[^。；;\\n]{0,12}?的|付[^。；;\\n]{0,8}?的)" + NEAR
                    + "([0-9]+(?:\\.[0-9]+)?)\\s*%");
    private static final Pattern DURATION = Pattern.compile(
            "(?:工期|交付期|交货期|建设周期|服务期|履约期限|合同期限)" + NEAR
                    + "(?:为|不超过|不长于|不多于|≤)?\\s*([0-9]+|" + CN_NUM + ")\\s*(日历天|工作日|天|日|个月|月|年)");
    private static final Pattern PAYMENT_TERM_KW = Pattern.compile(
            "(?:账期|付款期限|付款周期)" + NEAR
                    + "(?:为|不超过|不长于|≤)?\\s*([0-9]+|" + CN_NUM + ")\\s*(?:个)?(?:工作日|天|日)");
    private static final Pattern PAYMENT_TERM_AFTER = Pattern.compile(
            "(?:验收|交付|到货|开票|结算|签收)后\\s*([0-9]+|" + CN_NUM + ")\\s*(?:个)?(?:工作日|天|日)"
                    + "[^。；;\\n]{0,6}?(?:付款|支付|付清)");

    public DocumentFacts extract(List<String> blocks) {
        return extract(String.join("\n", blocks));
    }

    public DocumentFacts extract(String text) {
        DocumentFacts facts = new DocumentFacts();
        if (text == null || text.isBlank()) {
            return facts;
        }
        String tableText = tableText(text);
        if (!tableText.isBlank()) {
            extractAll(tableText, CONF_TABLE, "【前附表/表格】", facts);
        }
        extractAll(text, CONF_EXPLICIT, "", facts);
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

    private void extractAll(String text, double conf, String tag, DocumentFacts facts) {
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
        extractScore(text, conf, tag, facts);
        extractPaymentRatios(text, conf, tag, facts);
        extractDuration(text, conf, tag, facts);
        extractPaymentTerm(text, conf, tag, facts);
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

    private void extractScore(String text, double conf, String tag, DocumentFacts facts) {
        if (facts.scoreTotal().isEmpty()) {
            Matcher total = SCORE_TOTAL.matcher(text);
            if (total.find()) {
                facts.put(FactValue.num(DocumentFacts.SCORE_TOTAL,
                        new BigDecimal(total.group(1)), "score", conf, "rule",
                        tag + quote(total.group())));
            } else {
                Matcher hundred = SCORE_HUNDRED.matcher(text);
                if (hundred.find()) {
                    facts.put(FactValue.num(DocumentFacts.SCORE_TOTAL,
                            new BigDecimal("100"), "score", CONF_INFERRED, "rule",
                            tag + quote(hundred.group()) + "（百分制推断总分100）"));
                }
            }
        }
        Matcher item = SCORE_ITEM.matcher(text);
        while (item.find()) {
            putIfAbsent(facts, FactValue.num(DocumentFacts.SCORE_ITEM_PREFIX + item.group(1),
                    new BigDecimal(item.group(2)), "score", conf, "rule",
                    tag + quote(item.group())));
        }
    }

    private void extractPaymentRatios(String text, double conf, String tag, DocumentFacts facts) {
        Matcher pct = PAYMENT_NODE_PCT.matcher(text);
        while (pct.find()) {
            putPaymentNode(facts, normalizeNode(pct.group(1)),
                    new BigDecimal(pct.group(2)).movePointLeft(2), conf,
                    tag + quote(pct.group()));
        }
        Matcher cn = PAYMENT_NODE_CN.matcher(text);
        while (cn.find()) {
            Double v = chineseNumber(cn.group(2));
            if (v != null) {
                putPaymentNode(facts, normalizeNode(cn.group(1)),
                        BigDecimal.valueOf(v).movePointLeft(2), conf,
                        tag + quote(cn.group()));
            }
        }
        if (facts.paymentRatios().isEmpty()) {
            Matcher generic = PAYMENT_GENERIC_PCT.matcher(text);
            if (generic.find()) {
                facts.put(FactValue.num(DocumentFacts.PAYMENT_RATIO_PREFIX + "付款",
                        new BigDecimal(generic.group(1)).movePointLeft(2), "ratio",
                        CONF_INFERRED, "rule", tag + quote(generic.group()) + "（泛称付款比例）"));
            }
        }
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
