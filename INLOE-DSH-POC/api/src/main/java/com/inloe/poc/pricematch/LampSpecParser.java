package com.inloe.poc.pricematch;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 灯具规格归一化：灯具族/功率/色温/IP/应急/尺寸。纯规则可测。
 * 清单品名常为通用名（普通灯具/荧光灯/装饰灯），真实名称在特征描述「名称：」后，
 * 价格库品名与规格亦然，故族判定以「名称：」段优先、全文本兜底。
 */
public final class LampSpecParser {
    public record LampSpec(String family, Double powerW, Integer colorTempK, Integer ip,
                           boolean emergency, boolean explosionProof, String sizeKey,
                           boolean sensing) {}

    private static final Pattern NAME_SEG = Pattern.compile("名称\\s*[:：]\\s*([^\\n\\r;；]+)");
    private static final Pattern POWER_N = Pattern.compile("(\\d+)\\s*[*xX×]\\s*(\\d+(?:\\.\\d+)?)\\s*[Ww](?![/a-zA-Z])");
    private static final Pattern POWER = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*[Ww](?![/a-zA-Z])");
    private static final Pattern COLOR = Pattern.compile("(\\d{4})\\s*[Kk](?![a-zA-Z])");
    private static final Pattern IP = Pattern.compile("(?i)IP\\s*(\\d{2})");
    private static final Pattern SIZE2 = Pattern.compile("(\\d{3,4})\\s*[*xX×]\\s*(\\d{3,4})");
    private static final Pattern DIA = Pattern.compile("[Φφ]\\s*(\\d{2,4})");
    private static final Pattern LENGTH_M = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*m(?![a-zA-Z])", Pattern.CASE_INSENSITIVE);

    private LampSpecParser() {}

    static String norm(String s) {
        return s == null ? "" : s.replaceAll("\\s+", "").toUpperCase();
    }

    /** 灯具族判定：族词典与顺序来自物料本体配置 lamp.families（#57），顺序敏感。 */
    public static String familyOf(String text) {
        String t = norm(text);
        if (t.isEmpty()) return "";
        var onto = OntologyConfig.get().lamp();
        // 非灯具（价格库混入的开关插座洁具等）不入族，例外词命中则放行
        if (OntologyConfig.containsAny(t, onto.exclusions())
                && !OntologyConfig.containsAny(t, onto.exclusionExceptions())) return "";
        for (var fam : onto.families())
            if (OntologyConfig.containsAny(t, fam.keywords())) return fam.value();
        return "";
    }

    static boolean containsAny(String t, String... keys) {
        for (String k : keys) if (t.contains(k)) return true;
        return false;
    }

    public static LampSpec parse(String name, String specText) {
        String all = (name == null ? "" : name) + " " + (specText == null ? "" : specText);
        String seg = "";
        Matcher nm = NAME_SEG.matcher(all);
        if (nm.find()) seg = nm.group(1);
        String family = familyOf(seg);
        if (family.isEmpty()) family = familyOf(name);
        if (family.isEmpty()) family = familyOf(all);
        // 泛称修正：感应控制灯配灯管归直管族；防水防尘灯具吸顶安装归吸顶族（词表在本体配置）
        var onto = OntologyConfig.get().lamp();
        if (onto.genericFamily().equals(family)
                && OntologyConfig.containsAny(norm(all), onto.correctionTubeKeywords()))
            family = "直管日光";
        if ((onto.genericFamily().equals(family)
                || ("直管日光".equals(family)
                    && OntologyConfig.containsAny(norm(seg), onto.correctionWaterproofKeywords())))
                && OntologyConfig.containsAny(norm(all), onto.correctionCeilingKeywords()))
            family = "吸顶灯";

        // 功率：优先 n*W 总功率；排除应急功率标注段与色温误读，取规格段首个
        Double power = null;
        String powerSrc = all.replaceAll("应急\\s*\\d+(?:\\.\\d+)?\\s*[Ww]", " ");
        Matcher pn = POWER_N.matcher(powerSrc);
        if (pn.find()) power = Integer.parseInt(pn.group(1)) * Double.parseDouble(pn.group(2));
        else {
            Matcher p = POWER.matcher(powerSrc);
            // 跳过过大的电源功率（>200W 多为应急电源/主机，非灯具本体）
            while (p.find()) {
                double v = Double.parseDouble(p.group(1));
                if (v <= onto.maxPowerW()) { power = v; break; }
            }
        }
        Integer color = null;
        Matcher cm = COLOR.matcher(all);
        if (cm.find()) color = Integer.valueOf(cm.group(1));
        Integer ip = null;
        Matcher im = IP.matcher(all);
        if (im.find()) ip = Integer.valueOf(im.group(1));
        boolean emergency = OntologyConfig.containsAny(norm(all), onto.emergencyKeywords());
        boolean explosion = OntologyConfig.containsAny(norm(all), onto.explosionKeywords());
        boolean sensing = OntologyConfig.containsAny(norm(all), onto.sensingKeywords());
        String sizeKey = "";
        Matcher s2 = SIZE2.matcher(all);
        if (s2.find()) sizeKey = s2.group(1) + "x" + s2.group(2);
        else {
            Matcher d = DIA.matcher(all);
            if (d.find()) sizeKey = "Φ" + d.group(1);
            else {
                Matcher lm = LENGTH_M.matcher(all);
                if (lm.find()) sizeKey = lm.group(1) + "m";
            }
        }
        return new LampSpec(family, power, color, ip, emergency, explosion, sizeKey, sensing);
    }

    /** 是否灯具行（品类/名称/规格任一命中灯具族或灯具品类词）。 */
    public static boolean isLampLine(String category, String name, String specText) {
        String c = norm(category);
        if (OntologyConfig.containsAny(c, OntologyConfig.get().lamp().categoryKeywords())) return true;
        return !parse(name, specText).family().isEmpty();
    }
}
