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

    /** 灯具族判定。顺序敏感：指示/应急先于吸顶壁灯，感应吸顶归吸顶族带 sensing 标记。 */
    public static String familyOf(String text) {
        String t = norm(text);
        if (t.isEmpty()) return "";
        // 非灯具（价格库混入的开关插座洁具等）不入族
        if (containsAny(t, "开关", "插座", "坐便", "洗脸盆", "水龙头", "角阀", "小便器", "大便器",
                "排风扇", "排气扇", "呼叫", "面板", "软管", "吊链", "盖碗", "座灯头", "电源", "主机")
                && !containsAny(t, "指示灯", "标志灯", "应急灯", "吸顶灯", "壁灯", "日光灯",
                        "安全出口", "疏散", "标志", "出口")) return "";
        if (containsAny(t, "指示灯", "标志灯", "安全出口", "疏散", "方向标志", "楼层显示", "层号", "避难间", "信号箱"))
            return "指示标志";
        if (containsAny(t, "应急照明", "消防应急", "应急吸顶", "应急壁灯", "应急直管", "应急灯具", "应急单管", "应急双管", "应急灯"))
            return "应急照明";
        if (containsAny(t, "筒灯", "斗胆")) return "筒灯";
        if (containsAny(t, "平板灯", "教室灯", "黑板灯")) return "平板灯";
        if (containsAny(t, "灯带", "灯条")) return "灯带";
        if (containsAny(t, "射灯")) return "射灯";
        if (containsAny(t, "球泡", "灯泡")) return "球泡";
        if (containsAny(t, "吸顶灯")) return "吸顶灯";
        if (containsAny(t, "日光灯", "直管", "荧光灯", "灯管", "支架灯", "长条灯", "三防灯", "防潮灯", "防尘灯", "防水灯", "防爆灯", "隔爆灯"))
            return "直管日光";
        if (containsAny(t, "壁灯", "壁装灯", "电井灯")) return "壁灯";
        if (containsAny(t, "感应灯", "节能灯", "障碍灯", "消毒灯", "普通灯具", "装饰灯")) return "其他灯具";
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
        // 泛称修正：感应控制灯配灯管归直管族；防水防尘灯具吸顶安装归吸顶族
        if ("其他灯具".equals(family) && norm(all).contains("灯管")) family = "直管日光";
        if (("其他灯具".equals(family)
                || ("直管日光".equals(family) && containsAny(norm(seg), "防水", "防尘", "防潮")))
                && containsAny(norm(all), "吸顶安装", "吸顶式")) family = "吸顶灯";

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
                if (v <= 200) { power = v; break; }
            }
        }
        Integer color = null;
        Matcher cm = COLOR.matcher(all);
        if (cm.find()) color = Integer.valueOf(cm.group(1));
        Integer ip = null;
        Matcher im = IP.matcher(all);
        if (im.find()) ip = Integer.valueOf(im.group(1));
        boolean emergency = containsAny(norm(all), "应急", "蓄电池", "DC36V", "DC24V", "BLJC", "BLZC", "ZFJC", "ZLZC");
        boolean explosion = norm(all).contains("防爆") || norm(all).contains("隔爆");
        boolean sensing = containsAny(norm(all), "感应", "声控", "声光控", "雷达");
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
        if (c.contains("灯具") || c.contains("照明")) return true;
        return !parse(name, specText).family().isEmpty();
    }
}
