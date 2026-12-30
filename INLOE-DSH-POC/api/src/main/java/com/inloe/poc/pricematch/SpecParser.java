package com.inloe.poc.pricematch;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 规格归一化：宽/高/厚度/材质/表面处理/类型。纯规则可测，模型只消歧不在此层。 */
public final class SpecParser {
    public record Spec(Integer width, Integer height, Double thickness, String material,
                       String finish, String type, boolean withCover, boolean coverOnly) {}

    private static final Pattern DIM3 = Pattern.compile("(\\d{2,4})\\s*[*xX×]\\s*(\\d{2,4})\\s*[*xX×]\\s*(\\d+(?:\\.\\d+)?)");
    private static final Pattern DIM2 = Pattern.compile("(\\d{2,4})\\s*[*xX×]\\s*(\\d{2,4})");
    private static final Pattern WIDTH = Pattern.compile("(?:宽|W)\\s*(\\d{2,4})", Pattern.CASE_INSENSITIVE);

    private SpecParser() {}

    public static Spec parse(String name, String specText) {
        String all = ((name == null ? "" : name) + " " + (specText == null ? "" : specText));
        Integer w = null, h = null; Double t = null;
        Matcher m3 = DIM3.matcher(all);
        if (m3.find()) { w = Integer.valueOf(m3.group(1)); h = Integer.valueOf(m3.group(2)); t = Double.valueOf(m3.group(3)); }
        else {
            Matcher m2 = DIM2.matcher(all);
            if (m2.find()) { w = Integer.valueOf(m2.group(1)); h = Integer.valueOf(m2.group(2)); }
            else { Matcher mw = WIDTH.matcher(all); if (mw.find()) w = Integer.valueOf(mw.group(1)); }
        }
        String material = all.contains("不锈钢") ? "不锈钢" : "镀锌钢";
        String finish = all.contains("热镀锌") || all.contains("热浸锌") ? "热镀锌"
                : all.contains("喷涂") ? "喷涂" : all.contains("防火") ? "防火" : "";
        String type = all.contains("托盘") ? "托盘式" : all.contains("槽式") ? "槽式"
                : all.contains("梯式") ? "梯式" : all.contains("线槽") ? "线槽" : "";
        boolean coverOnly = all.contains("盖板") && !all.contains("桥架") && !all.contains("线槽");
        boolean withCover = all.contains("带盖板") || all.contains("含盖板");
        return new Spec(w, h, t, material, finish, type, withCover, coverOnly);
    }
}
