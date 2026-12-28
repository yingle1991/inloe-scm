package com.inloe.poc.bid.supplier;

import com.inloe.poc.bid.parse.BidDocumentParser;
import com.inloe.poc.bid.parse.BidParseResult;
import com.inloe.poc.bid.parse.BidParsedBlock;
import com.inloe.poc.bid.supplier.SupplierMaterialStore.ChunkDraft;
import com.inloe.poc.bid.supplier.SupplierMaterialStore.Material;
import com.inloe.poc.bid.supplier.SupplierMaterialStore.Qualification;
import com.inloe.poc.bid.supplier.SupplierMaterialStore.QualificationInput;
import com.inloe.poc.storage.ObjectKeys;
import com.inloe.poc.storage.ObjectStorageClient;
import com.inloe.poc.storage.ObjectStorageProperties;
import com.inloe.poc.storage.ObjectStorageService;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * 供应商内部资料库服务：
 * 1) 文本资料上传 → 对象存储（租户供应商域）→ 本地解析文本块 → 台账落库；
 * 2) 资质/资信/业绩结构化台账维护（有效期与状态口径统一）；
 * 3) 千帆知识库文档映射登记（当前千帆客户端无上传接口，一期不伪造写入）。
 */
@Service
public class SupplierMaterialService {

    private static final long DEFAULT_MAX_BYTES = 100L * 1024 * 1024;
    private static final int MAX_CHUNK_CHARS = 4000;
    private static final int MAX_PARSED_TEXT_CHARS = 1_000_000;

    private static final Map<String, String> CONTENT_TYPES = Map.of(
            "pdf", "application/pdf",
            "docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "txt", "text/plain",
            "md", "text/markdown");

    private final SupplierMaterialStore store;
    private final ObjectProvider<ObjectStorageService> storageProvider;
    private final ObjectProvider<ObjectStorageProperties> propsProvider;
    private final BidDocumentParser parser;

    public SupplierMaterialService(SupplierMaterialStore store,
            ObjectProvider<ObjectStorageService> storageProvider,
            ObjectProvider<ObjectStorageProperties> propsProvider,
            BidDocumentParser parser) {
        this.store = store;
        this.storageProvider = storageProvider;
        this.propsProvider = propsProvider;
        this.parser = parser;
    }

    public Map<String, Object> upload(String tenantId, String supplierSubject, String materialType,
            String title, byte[] bytes, String filename, String actor, String actorName) {
        String subject = requireSubject(supplierSubject);
        String type = requireType(materialType, "other");
        String cleanName = safeFilename(filename);
        String contentType = contentTypeOf(cleanName);
        long maxBytes = maxBytes();
        if (bytes == null || bytes.length == 0) {
            throw new IllegalArgumentException("文件内容为空，请重新上传");
        }
        if (bytes.length > maxBytes) {
            throw new IllegalArgumentException("文件超出上限：" + bytes.length + " B，最大 " + maxBytes + " B");
        }
        ObjectStorageService storage = storageProvider.getIfAvailable();
        if (storage == null) {
            throw new IllegalArgumentException("对象存储未启用，无法上传供应商内部资料");
        }
        String cleanTitle = trim(title);
        if (cleanTitle == null) {
            cleanTitle = cleanName;
        }
        if (cleanTitle.length() > 255) {
            throw new IllegalArgumentException("资料标题过长（最多 255 字）");
        }

        String materialId = newId("smat_");
        String storageKey = ObjectKeys.supplierKey(tenantId, materialId);
        String sha256 = sha256(bytes);
        store.insertMaterial(materialId, tenantId, subject, type, cleanTitle, cleanName, contentType,
                bytes.length, sha256, storageKey, actor, actorName);
        try {
            storage.putSupplier(tenantId, storageKey, bytes, contentType);
            ObjectStorageClient.ObjectStat stat = storage.headSupplier(tenantId, storageKey);
            if (stat == null || stat.size() != bytes.length) {
                throw new IllegalStateException("对象存储校验失败：文件大小不一致");
            }
        } catch (RuntimeException e) {
            store.markMaterialParsed(tenantId, subject, materialId, "FAILED",
                    cut("对象存储写入失败：" + safeMessage(e), 255), null, null, 0);
            throw new IllegalStateException("对象存储写入失败：" + safeMessage(e));
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("materialId", materialId);
        result.put("title", cleanTitle);
        result.put("filename", cleanName);
        result.put("materialType", type);
        result.put("sizeBytes", bytes.length);
        try {
            BidParseResult parsed = parser.parse(bytes, cleanName, contentType);
            List<ChunkDraft> chunks = toChunks(parsed);
            if (chunks.isEmpty()) {
                store.markMaterialParsed(tenantId, subject, materialId, "FAILED", "未提取到可用文本",
                        null, pageCount(parsed), 0);
                result.put("parseStatus", "FAILED");
                result.put("parseError", "未提取到可用文本");
                result.put("chunkCount", 0);
                return result;
            }
            String text = joinText(parsed, chunks);
            store.replaceChunks(tenantId, subject, materialId, chunks);
            Integer pages = pageCount(parsed);
            store.markMaterialParsed(tenantId, subject, materialId, "PARSED", null, text, pages,
                    chunks.size());
            result.put("parseStatus", "PARSED");
            result.put("chunkCount", chunks.size());
            result.put("pageCount", pages);
        } catch (RuntimeException e) {
            String reason = cut("文档解析失败：" + safeMessage(e), 255);
            store.markMaterialParsed(tenantId, subject, materialId, "FAILED", reason, null, null, 0);
            result.put("parseStatus", "FAILED");
            result.put("parseError", reason);
            result.put("chunkCount", 0);
        }
        return result;
    }

    public Material registerKbMapping(String tenantId, String supplierSubject, String materialId,
            String kbDocumentId, String kbKnowledgebaseId, String kbProjectId) {
        String subject = requireSubject(supplierSubject);
        Material material = store.findMaterial(tenantId, subject, materialId)
                .orElseThrow(() -> new IllegalArgumentException("内部资料不存在或不属于当前投标人：" + materialId));
        String docId = trim(kbDocumentId);
        if (docId == null) {
            throw new IllegalArgumentException("请填写千帆知识库文档 ID（kb_document_id）");
        }
        requireMaxLength("千帆知识库文档 ID", docId, 128);
        String kbId = trim(kbKnowledgebaseId);
        String projId = trim(kbProjectId);
        if (kbId != null) {
            requireMaxLength("千帆知识库 ID", kbId, 128);
        }
        if (projId != null) {
            requireMaxLength("千帆项目 ID", projId, 128);
        }
        String status = "REGISTERED";
        int updated = store.updateKbMapping(tenantId, subject, material.materialId(), docId, kbId, projId, status);
        if (updated == 0) {
            throw new IllegalArgumentException("内部资料不存在或不属于当前投标人：" + material.materialId());
        }
        return store.findMaterial(tenantId, subject, material.materialId())
                .orElseThrow(() -> new IllegalStateException("映射登记后读取失败：" + material.materialId()));
    }

    public Qualification saveQualification(String tenantId, String supplierSubject, String qualificationId,
            String materialType, String name, String certNo, String issuer, String levelOrScope,
            LocalDate validFrom, LocalDate validTo, String status, String sourceMaterialId, String assetId,
            String fieldsJson, String actor) {
        String subject = requireSubject(supplierSubject);
        String type = requireType(materialType, "qualification");
        String cleanName = trim(name);
        if (cleanName == null) {
            throw new IllegalArgumentException("资质/证书名称不能为空");
        }
        requireMaxLength("资质名称", cleanName, 255);
        String cleanCertNo = trim(certNo);
        String cleanIssuer = trim(issuer);
        String cleanScope = trim(levelOrScope);
        if (cleanCertNo != null) {
            requireMaxLength("证书编号", cleanCertNo, 128);
        }
        if (cleanIssuer != null) {
            requireMaxLength("发证机关", cleanIssuer, 255);
        }
        if (cleanScope != null) {
            requireMaxLength("等级/范围", cleanScope, 255);
        }
        if (validFrom != null && validTo != null && validFrom.isAfter(validTo)) {
            throw new IllegalArgumentException("有效期开始日期不能晚于截止日期");
        }
        String cleanStatus = trim(status);
        if (cleanStatus == null) {
            cleanStatus = "active";
        }
        if (!SupplierMaterialTypes.QUALIFICATION_STATUSES.contains(cleanStatus)) {
            throw new IllegalArgumentException("资质状态须为 active/expired/revoked/draft");
        }
        String materialId = trim(sourceMaterialId);
        if (materialId != null) {
            store.findMaterial(tenantId, subject, materialId)
                    .orElseThrow(() -> new IllegalArgumentException("来源内部资料不存在或不属于当前投标人：" + materialId));
        }
        String cleanAssetId = trim(assetId);
        if (cleanAssetId != null) {
            requireMaxLength("证书资产 ID", cleanAssetId, 32);
        }
        String cleanFields = trim(fieldsJson);
        if (cleanFields != null) {
            requireMaxLength("扩展字段", cleanFields, 20_000);
        }
        String id = trim(qualificationId);
        QualificationInput input = new QualificationInput(type, cleanName, cleanCertNo, cleanIssuer, cleanScope,
                validFrom, validTo, cleanStatus, materialId, cleanAssetId, cleanFields);
        return store.saveQualification(id, tenantId, subject, input, actor);
    }

    public boolean deleteQualification(String tenantId, String supplierSubject, String qualificationId) {
        return store.deleteQualification(tenantId, requireSubject(supplierSubject), qualificationId) > 0;
    }

    public List<String> listKnownSubjects(String tenantId, int limit) {
        return store.listSubjects(tenantId, limit);
    }

    /** 工作台视图数据：资料列表 + 有效/过期资质 + 汇总。 */
    public Map<String, Object> view(String tenantId, String supplierSubject, LocalDate today) {
        String subject = trim(supplierSubject);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("subject", subject == null ? "" : subject);
        if (subject == null) {
            out.put("materials", List.of());
            out.put("qualifications", List.of());
            out.put("summary", emptySummary());
            return out;
        }
        LocalDate day = today == null ? LocalDate.now() : today;
        List<Map<String, Object>> materials = new ArrayList<>();
        int parsed = 0;
        int kbMapped = 0;
        int parseFailed = 0;
        for (Material m : store.listMaterials(tenantId, subject, null, 200)) {
            if ("PARSED".equals(m.parseStatus())) {
                parsed++;
            } else if ("FAILED".equals(m.parseStatus())) {
                parseFailed++;
            }
            boolean mapped = m.kbDocumentId() != null && !m.kbDocumentId().isBlank();
            if (mapped) {
                kbMapped++;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("materialId", m.materialId());
            row.put("materialType", m.materialType());
            row.put("materialTypeLabel", SupplierMaterialTypes.typeLabel(m.materialType()));
            row.put("title", m.title());
            row.put("filename", m.filename());
            row.put("contentType", m.contentType());
            row.put("sizeBytes", m.sizeBytes());
            row.put("parseStatus", m.parseStatus());
            row.put("parseStatusLabel", SupplierMaterialTypes.parseStatusLabel(m.parseStatus()));
            row.put("parseError", nullToEmpty(m.parseError()));
            row.put("pageCount", m.pageCount());
            row.put("chunkCount", m.chunkCount());
            row.put("kbDocumentId", nullToEmpty(m.kbDocumentId()));
            row.put("kbKnowledgebaseId", nullToEmpty(m.kbKnowledgebaseId()));
            row.put("kbProjectId", nullToEmpty(m.kbProjectId()));
            row.put("kbSyncStatus", m.kbSyncStatus());
            row.put("kbStatusLabel", SupplierMaterialTypes.kbStatusLabel(m.kbSyncStatus()));
            row.put("kbMapped", mapped);
            row.put("createdByName", nullToEmpty(m.createdByName()));
            row.put("createdAt", nullToEmpty(m.createdAt()));
            row.put("preview", cut(firstNonBlank(m.parsedText()), 160));
            materials.add(row);
        }
        List<Map<String, Object>> qualifications = new ArrayList<>();
        int active = 0;
        int invalid = 0;
        int expiring = 0;
        for (Qualification q : store.listQualifications(tenantId, subject)) {
            boolean effective = SupplierMaterialTypes.isEffective(q.status(), q.validFrom(), q.validTo(), day);
            String effectiveStatus = SupplierMaterialTypes.effectiveStatus(
                    q.status(), q.validFrom(), q.validTo(), day);
            String validity = SupplierMaterialTypes.validityLabel(q.status(), q.validFrom(), q.validTo(), day);
            if (effective) {
                active++;
                if (validity.startsWith("临期")) {
                    expiring++;
                }
            } else if (!"draft".equals(q.status())) {
                invalid++;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("qualificationId", q.qualificationId());
            row.put("materialType", q.materialType());
            row.put("materialTypeLabel", SupplierMaterialTypes.typeLabel(q.materialType()));
            row.put("name", q.name());
            row.put("certNo", nullToEmpty(q.certNo()));
            row.put("issuer", nullToEmpty(q.issuer()));
            row.put("levelOrScope", nullToEmpty(q.levelOrScope()));
            row.put("validFrom", q.validFrom() == null ? "" : q.validFrom().toString());
            row.put("validTo", q.validTo() == null ? "" : q.validTo().toString());
            row.put("status", q.status());
            row.put("statusLabel", SupplierMaterialTypes.statusLabel(q.status()));
            row.put("effectiveStatus", effectiveStatus);
            row.put("effectiveStatusLabel", SupplierMaterialTypes.statusLabel(effectiveStatus));
            row.put("validityLabel", validity);
            row.put("effective", effective);
            row.put("sourceMaterialId", nullToEmpty(q.sourceMaterialId()));
            row.put("assetId", nullToEmpty(q.assetId()));
            row.put("fieldsJson", nullToEmpty(q.fieldsJson()));
            row.put("verifiedBy", nullToEmpty(q.verifiedBy()));
            row.put("verifiedAt", nullToEmpty(q.verifiedAt()));
            row.put("createdAt", nullToEmpty(q.createdAt()));
            row.put("updatedAt", nullToEmpty(q.updatedAt()));
            qualifications.add(row);
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("materialsTotal", materials.size());
        summary.put("parsed", parsed);
        summary.put("parseFailed", parseFailed);
        summary.put("kbMapped", kbMapped);
        summary.put("qualificationsTotal", qualifications.size());
        summary.put("qualificationsActive", active);
        summary.put("qualificationsInvalid", invalid);
        summary.put("qualificationsExpiring", expiring);
        out.put("materials", materials);
        out.put("qualifications", qualifications);
        out.put("summary", summary);
        return out;
    }

    private static Map<String, Object> emptySummary() {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("materialsTotal", 0);
        summary.put("parsed", 0);
        summary.put("parseFailed", 0);
        summary.put("kbMapped", 0);
        summary.put("qualificationsTotal", 0);
        summary.put("qualificationsActive", 0);
        summary.put("qualificationsInvalid", 0);
        summary.put("qualificationsExpiring", 0);
        return summary;
    }

    private static List<ChunkDraft> toChunks(BidParseResult parsed) {
        List<ChunkDraft> chunks = new ArrayList<>();
        if (parsed == null || parsed.blocks() == null) {
            return chunks;
        }
        for (BidParsedBlock block : parsed.blocks()) {
            if (block == null || block.text() == null || block.text().isBlank()) {
                continue;
            }
            String text = cut(block.text().strip(), MAX_CHUNK_CHARS);
            chunks.add(new ChunkDraft(chunks.size(), block.kind(), cut(block.locator(), 500), text,
                    text.codePointCount(0, text.length())));
        }
        return chunks;
    }

    private static String joinText(BidParseResult parsed, List<ChunkDraft> chunks) {
        StringBuilder sb = new StringBuilder();
        for (ChunkDraft chunk : chunks) {
            if (sb.length() >= MAX_PARSED_TEXT_CHARS) {
                break;
            }
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(chunk.text());
        }
        String text = sb.toString();
        return text.length() > MAX_PARSED_TEXT_CHARS ? text.substring(0, MAX_PARSED_TEXT_CHARS) : text;
    }

    private long maxBytes() {
        ObjectStorageProperties props = propsProvider.getIfAvailable();
        return props == null || props.maxObjectBytes() <= 0 ? DEFAULT_MAX_BYTES : props.maxObjectBytes();
    }

    private static String requireSubject(String subject) {
        String clean = trim(subject);
        if (clean == null) {
            throw new IllegalArgumentException("必须指定投标人主体（supplier_subject）");
        }
        if (clean.length() > 255) {
            throw new IllegalArgumentException("投标人主体名称过长（最多 255 字）");
        }
        return clean;
    }

    private static String requireType(String type, String defaultType) {
        String clean = trim(type);
        if (clean == null) {
            clean = defaultType;
        }
        if (!SupplierMaterialTypes.MATERIAL_TYPES.contains(clean)) {
            throw new IllegalArgumentException("资料类型须为：" + String.join("/", SupplierMaterialTypes.MATERIAL_TYPES));
        }
        return clean;
    }

    private static String contentTypeOf(String filename) {
        int dot = filename.lastIndexOf('.');
        String ext = dot < 0 ? "" : filename.substring(dot + 1).toLowerCase(Locale.ROOT);
        if ("doc".equals(ext)) {
            throw new IllegalArgumentException("旧版 .doc 暂不支持原文解析，请另存为 .docx 后上传");
        }
        String contentType = CONTENT_TYPES.get(ext);
        if (contentType == null) {
            throw new IllegalArgumentException("仅支持 PDF、Word（.docx）、Excel（.xlsx）与纯文本（.txt/.md）；图片/OCR 将在二期支持");
        }
        return contentType;
    }

    private static String safeFilename(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("文件名不能为空");
        }
        String normalized = raw.replace('\\', '/');
        String name = normalized.substring(normalized.lastIndexOf('/') + 1).trim();
        if (name.isEmpty()) {
            throw new IllegalArgumentException("文件名不能为空");
        }
        return name.length() > 255 ? name.substring(0, 255) : name;
    }

    private static void requireMaxLength(String label, String value, int max) {
        if (value != null && value.codePointCount(0, value.length()) > max) {
            throw new IllegalArgumentException(label + "过长（最多 " + max + " 字）");
        }
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    private static Integer pageCount(BidParseResult parsed) {
        if (parsed == null || parsed.stats() == null) {
            return null;
        }
        Object pages = parsed.stats().get("pages");
        return pages instanceof Number n ? n.intValue() : null;
    }

    private static String safeMessage(Throwable e) {
        String text = e.getMessage();
        return text == null || text.isBlank() ? e.getClass().getSimpleName() : text;
    }

    private static String firstNonBlank(String text) {
        return text == null ? "" : text.replaceAll("\\s+", " ").strip();
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private static String trim(String value) {
        if (value == null) {
            return null;
        }
        String t = value.strip();
        return t.isEmpty() ? null : t;
    }

    private static String cut(String text, int max) {
        if (text == null) {
            return "";
        }
        if (text.codePointCount(0, text.length()) <= max) {
            return text;
        }
        return text.substring(0, text.offsetByCodePoints(0, max)) + "…";
    }

    private static String newId(String prefix) {
        return prefix + UUID.randomUUID().toString().replace("-", "").substring(0, 22);
    }

    public Optional<Material> findMaterial(String tenantId, String supplierSubject, String materialId) {
        return store.findMaterial(tenantId, supplierSubject, materialId);
    }
}
