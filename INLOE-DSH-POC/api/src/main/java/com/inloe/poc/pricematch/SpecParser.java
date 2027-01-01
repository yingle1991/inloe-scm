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
        // 材质/表面处理/类型词典与盖板关系规则来自物料本体配置（#57），改词典不改代码
        var onto = OntologyConfig.get().bridge();
        String material = OntologyConfig.enumOf(onto.materials(), all);
        String finish = OntologyConfig.enumOf(onto.finishes(), all);
        String type = OntologyConfig.enumOf(onto.types(), all);
        boolean coverOnly = OntologyConfig.containsAny(all, onto.coverOnlyKeywords())
                && !OntologyConfig.containsAny(all, onto.coverOnlyExclude());
        boolean withCover = OntologyConfig.containsAny(all, onto.withCoverKeywords());
        return new Spec(w, h, t, material, finish, type, withCover, coverOnly);
    }
}
