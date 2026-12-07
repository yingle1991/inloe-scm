package com.inloe.poc.bid;

import com.inloe.poc.bid.export.BidPlanWorkbook;
import com.inloe.poc.bid.export.BidReportDocument;
import com.inloe.poc.bid.tools.BidToolException;
import com.inloe.poc.storage.ObjectStorageException;
import com.inloe.poc.storage.ObjectStorageService;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * 导出服务：条款/结论表现算 → 生成 xlsx/docx → 对象存储落盘 → 产物表登记。
 * 不调模型；未启用对象存储时明确报不可用，不降级到本地磁盘。
 */
@Service
public class BidExportService {

    private static final int DOC_LIMIT = 500;
    private static final long MAX_ARTIFACT_BYTES = 64L * 1024 * 1024;

    private final BidClauseStore clauses;
    private final BidDocumentRepository documents;
    private final BidBlockStore blocks;
    private final BidFindingStore findings;
    private final BidArtifactStore artifacts;
    private final BidProjectRepository projects;
    private final ObjectProvider<ObjectStorageService> storageProvider;

    public BidExportService(BidClauseStore clauses, BidDocumentRepository documents, BidBlockStore blocks,
            BidFindingStore findings, BidArtifactStore artifacts, BidProjectRepository projects,
            ObjectProvider<ObjectStorageService> storageProvider) {
        this.clauses = clauses;
        this.documents = documents;
        this.blocks = blocks;
        this.findings = findings;
        this.artifacts = artifacts;
        this.projects = projects;
        this.storageProvider = storageProvider;
    }

    public Map<String, Object> exportPlan(String tenantId, String projectId, String documentId,
            boolean includeDisabled, int limit, String actor) {
        List<Map<String, Object>> rows = requireClauses(tenantId, projectId, documentId, includeDisabled, limit);
        List<Map<String, Object>> summary = clauses.categorySummary(tenantId, projectId);
        Map<String, Object> matrix = clauses.themeSummary(tenantId, projectId, !includeDisabled);
        Map<String, Map<String, Object>> latest = findings.latestByClause(tenantId, projectId);

        byte[] raw = BidPlanWorkbook.build(projectName(tenantId, projectId), projectId, rows, latest, matrix, summary);
        String name = projectName(tenantId, projectId) + "-分派清单.xlsx";
        Map<String, Object> summaryMeta = new LinkedHashMap<>();
        summaryMeta.put("clauses", rows.size());
        summaryMeta.put("sheets", BidPlanWorkbook.sheetCount(raw));
        summaryMeta.put("categories", compactCategories(summary));
        String artifactId = save(tenantId, projectId, "plan", name, ".xlsx", raw, summaryMeta, actor,
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schemaVersion", BidConstants.SCHEMA_VERSION);
        result.put("artifactId", artifactId);
        result.put("name", name);
        result.put("kind", "plan");
        result.put("sizeBytes", raw.length);
        result.put("sha256", sha256(raw));
        result.put("clausesExported", rows.size());
        result.put("matrix", matrix);
        result.put("download", "/api/bid/artifacts/" + artifactId);
        return result;
    }

    public Map<String, Object> exportReport(String tenantId, String projectId, String documentId,
            boolean includeDisabled, int limit, String actor) {
        List<Map<String, Object>> rows = requireClauses(tenantId, projectId, documentId, includeDisabled, limit);
        List<BidDocumentView> docs = documents.list(tenantId, projectId, null, null, DOC_LIMIT);
        if (documentId != null && !documentId.isBlank()) {
            docs = docs.stream().filter(d -> documentId.equals(d.documentId())).toList();
        }
        Map<String, Integer> blockCounts = new LinkedHashMap<>();
        for (BidDocumentView doc : docs) {
            blockCounts.put(doc.documentId(), blocks.countByDocument(tenantId, projectId, doc.documentId()));
        }
        List<Map<String, Object>> summary = clauses.categorySummary(tenantId, projectId);
        Map<String, Object> matrix = clauses.themeSummary(tenantId, projectId, !includeDisabled);
        Map<String, Object> findingSummary = findings.summary(tenantId, projectId);

        byte[] raw = BidReportDocument.build(projectName(tenantId, projectId), projectId, docs, rows,
                blockCounts, matrix, summary, findingSummary);
        String name = projectName(tenantId, projectId) + "-招标文件解读报告.docx";
        Map<String, Object> summaryMeta = new LinkedHashMap<>();
        summaryMeta.put("clauses", rows.size());
        summaryMeta.put("documents", docs.size());
        summaryMeta.put("categories", compactCategories(summary));
        String artifactId = save(tenantId, projectId, "report", name, ".docx", raw, summaryMeta, actor,
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document");

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schemaVersion", BidConstants.SCHEMA_VERSION);
        result.put("artifactId", artifactId);
        result.put("name", name);
        result.put("kind", "report");
        result.put("sizeBytes", raw.length);
        result.put("sha256", sha256(raw));
        result.put("clausesReported", rows.size());
        result.put("clauseSummary", summary);
        result.put("download", "/api/bid/artifacts/" + artifactId);
        return result;
    }

    public Map<String, Object> listArtifacts(String tenantId, String projectId, String kind, int limit) {
        if (kind != null && !kind.isBlank() && !BidConstants.ARTIFACT_KINDS.contains(kind)) {
            throw BidToolException.badParam("kind 须为：" + String.join("/", BidConstants.ARTIFACT_KINDS));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schemaVersion", BidConstants.SCHEMA_VERSION);
        result.put("projectId", projectId);
        result.put("artifacts", artifacts.list(tenantId, projectId, kind, limit));
        return result;
    }

    public Download download(String tenantId, String projectId, String artifactId) {
        Map<String, Object> artifact = artifacts.find(tenantId, projectId, artifactId)
                .orElseThrow(() -> BidToolException.artifactNotFound(artifactId));
        String key = (String) artifact.get("storageKey");
        byte[] content;
        try {
            content = storage().readAll(tenantId, projectId, key, MAX_ARTIFACT_BYTES);
        } catch (ObjectStorageException e) {
            if (ObjectStorageException.OBJECT_NOT_FOUND.equals(e.code())) {
                throw BidToolException.artifactNotFound(artifactId);
            }
            throw BidToolException.storageUnavailable("读取产物失败：" + e.getMessage());
        }
        String kind = String.valueOf(artifact.get("kind"));
        String contentType = "report".equals(kind)
                ? "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                : "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
        return new Download(content, String.valueOf(artifact.get("name")), contentType);
    }

    public record Download(byte[] content, String name, String contentType) {
    }

    private List<Map<String, Object>> requireClauses(String tenantId, String projectId, String documentId,
            boolean includeDisabled, int limit) {
        List<Map<String, Object>> rows = clauses.list(tenantId, projectId, null, null, documentId,
                !includeDisabled, limit, 0);
        if (rows.isEmpty()) {
            throw BidToolException.badParam("该项目没有可导出的条款，请先解析文件并执行条款归口"
                    + "（或把 include_disabled 打开以包含低信号条目）");
        }
        return rows;
    }

    private String save(String tenantId, String projectId, String kind, String name, String extension,
            byte[] raw, Map<String, Object> summary, String actor, String contentType) {
        ObjectStorageService storage = storage();
        String artifactId = BidArtifactStore.newId();
        String key = tenantId + "/" + projectId + "/artifacts/" + artifactId + extension;
        try {
            storage.ensureBucket();
            storage.put(tenantId, projectId, key, raw, contentType);
        } catch (ObjectStorageException e) {
            throw BidToolException.storageUnavailable("写入产物失败：" + e.getMessage());
        }
        try {
            artifacts.insert(artifactId, tenantId, projectId, kind, name, key, sha256(raw), raw.length,
                    summary, actor);
            return artifactId;
        } catch (RuntimeException e) {
            try {
                storage.delete(tenantId, projectId, key);
            } catch (RuntimeException ignored) {
                // 清理失败不掩盖原始写库错误
            }
            throw e;
        }
    }

    private String projectName(String tenantId, String projectId) {
        return projects.findName(tenantId, projectId).orElse(projectId);
    }

    private ObjectStorageService storage() {
        ObjectStorageService storage = storageProvider.getIfAvailable();
        if (storage == null) {
            throw BidToolException.storageUnavailable(
                    "对象存储未启用，无法导出产物（需 inloe.object-storage.enabled=true）");
        }
        return storage;
    }

    private static Map<String, Object> compactCategories(List<Map<String, Object>> summary) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (Map<String, Object> item : summary) {
            int count = item.get("count") instanceof Number number ? number.intValue() : 0;
            if (count > 0) {
                map.put(String.valueOf(item.get("category")), count);
            }
        }
        return map;
    }

    static String sha256(byte[] raw) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(raw);
            StringBuilder out = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                out.append(Character.forDigit((b >> 4) & 0x0f, 16)).append(Character.forDigit(b & 0x0f, 16));
            }
            return out.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
