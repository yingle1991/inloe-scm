package com.inloe.poc.bid.supplier;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 供应商内部资料/资质台账的枚举、标签与有效期口径。 */
public final class SupplierMaterialTypes {

    public static final List<String> MATERIAL_TYPES = List.of(
            "license", "qualification", "credit", "certification",
            "performance", "personnel", "finance", "other");

    public static final Map<String, String> MATERIAL_TYPE_LABELS = new LinkedHashMap<>();

    public static final List<String> QUALIFICATION_STATUSES = List.of(
            "active", "expired", "revoked", "draft");

    public static final List<String> KB_SYNC_STATUSES = List.of(
            "UNREGISTERED", "REGISTERED", "PENDING", "FAILED");

    static {
        MATERIAL_TYPE_LABELS.put("license", "营业执照/许可");
        MATERIAL_TYPE_LABELS.put("qualification", "资质证书");
        MATERIAL_TYPE_LABELS.put("credit", "资信/信用证明");
        MATERIAL_TYPE_LABELS.put("certification", "管理体系认证");
        MATERIAL_TYPE_LABELS.put("performance", "业绩/案例");
        MATERIAL_TYPE_LABELS.put("personnel", "人员证书/团队");
        MATERIAL_TYPE_LABELS.put("finance", "财务资料");
        MATERIAL_TYPE_LABELS.put("other", "其他资料");
    }

    private SupplierMaterialTypes() {
    }

    public static String typeLabel(String type) {
        return MATERIAL_TYPE_LABELS.getOrDefault(type == null ? "" : type, type == null ? "" : type);
    }

    public static String statusLabel(String status) {
        return switch (status == null ? "" : status) {
            case "active" -> "有效";
            case "expired" -> "已过期";
            case "revoked" -> "已吊销/失效";
            case "draft" -> "草稿";
            default -> status == null ? "" : status;
        };
    }

    public static String parseStatusLabel(String status) {
        return switch (status == null ? "" : status) {
            case "PARSING" -> "解析中";
            case "PARSED" -> "已解析";
            case "FAILED" -> "解析失败";
            default -> status == null ? "" : status;
        };
    }

    public static String kbStatusLabel(String status) {
        return switch (status == null ? "" : status) {
            case "REGISTERED" -> "已登记千帆映射";
            case "PENDING" -> "待同步";
            case "FAILED" -> "同步失败";
            default -> "未登记";
        };
    }

    /** 业务有效：状态为 active 且在有效期内（未填截止日视为长期有效）。 */
    public static boolean isEffective(String status, LocalDate validFrom, LocalDate validTo, LocalDate today) {
        if (!"active".equals(status)) {
            return false;
        }
        LocalDate day = today == null ? LocalDate.now() : today;
        if (validFrom != null && validFrom.isAfter(day)) {
            return false;
        }
        return validTo == null || !validTo.isBefore(day);
    }

    /** 展示口径：即使台账状态为 active，超过截止日也标记为已过期。 */
    public static String effectiveStatus(String status, LocalDate validFrom, LocalDate validTo, LocalDate today) {
        if ("active".equals(status) && !isEffective(status, validFrom, validTo, today)) {
            return "expired";
        }
        return status == null ? "draft" : status;
    }

    public static String validityLabel(String status, LocalDate validFrom, LocalDate validTo, LocalDate today) {
        String effective = effectiveStatus(status, validFrom, validTo, today);
        if (!"active".equals(effective)) {
            return statusLabel(effective);
        }
        LocalDate day = today == null ? LocalDate.now() : today;
        if (validTo != null && !validTo.isAfter(day.plusDays(30))) {
            return "临期（30 天内）";
        }
        return "有效";
    }
}
