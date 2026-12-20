package com.inloe.poc.bid.writing;

import com.inloe.poc.bid.BidClauseStore;
import com.inloe.poc.bid.BidFindingStore;
import com.inloe.poc.bid.supplier.SupplierMaterialStore;
import com.inloe.poc.bid.supplier.SupplierMaterialStore.Chunk;
import com.inloe.poc.bid.supplier.SupplierMaterialStore.Qualification;
import com.inloe.poc.bid.supplier.SupplierMaterialTypes;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.KnowledgeChunk;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.QueryRequest;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.QueryResponse;
import com.inloe.poc.knowledge.QianfanKnowledgeProperties;
import com.inloe.poc.knowledge.QianfanKnowledgeService;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 写作证据包：招标要求底账 + 事前审核开放问题 + 当前投标人有效资质/内部资料片段 + 千帆知识库检索片段。
 * 千帆知识库未配置或调用异常、内部资料库未配置时只记录降级原因或返回空集，不阻断章节生成。
 */
@Component
public class BidWritingEvidence {

    private static final int CLAUSE_LIMIT = 200;
    private static final int FINDING_LIMIT = 200;
    private static final int CHUNK_CUT = 900;
    private static final int MATERIAL_CHUNK_CUT = 600;
    private static final int MATERIAL_CHUNK_LIMIT = 6;
    private static final int MATERIAL_CHUNK_SCAN = 500;

    private final BidClauseStore clauses;
    private final BidFindingStore findings;
    private final QianfanKnowledgeService knowledge;
    private final QianfanKnowledgeProperties knowledgeProps;
    private final BidWritingProperties props;
    private final SupplierMaterialStore materials;

    /** 兼容测试与未装配供应商资料库的装配点。 */
    public BidWritingEvidence(BidClauseStore clauses, BidFindingStore findings,
            QianfanKnowledgeService knowledge, QianfanKnowledgeProperties knowledgeProps,
            BidWritingProperties props) {
        this(clauses, findings, knowledge, knowledgeProps, props, null);
    }

    @Autowired
    public BidWritingEvidence(BidClauseStore clauses, BidFindingStore findings,
            QianfanKnowledgeService knowledge, QianfanKnowledgeProperties knowledgeProps,
            BidWritingProperties props, SupplierMaterialStore materials) {
        this.clauses = clauses;
        this.findings = findings;
        this.knowledge = knowledge;
        this.knowledgeProps = knowledgeProps;
        this.props = props;
        this.materials = materials;
    }

    public record Pack(List<Map<String, Object>> clauses, List<Map<String, Object>> kbChunks,
            List<Map<String, Object>> findings, List<String> degradedReasons,
            List<Map<String, Object>> qualifications, List<Map<String, Object>> materialChunks,
            List<Map<String, Object>> invalidQualifications, List<Map<String, Object>> assets) {

        /** 兼容旧构造点：仅含条款/千帆/审核问题。 */
        public Pack(List<Map<String, Object>> clauses, List<Map<String, Object>> kbChunks,
                List<Map<String, Object>> findings, List<String> degradedReasons) {
            this(clauses, kbChunks, findings, degradedReasons, List.of(), List.of(), List.of(), List.of());
        }

        public Map<String, Object> summary() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("clauses", clauses.size());
            map.put("kbChunks", kbChunks.size());
            map.put("findings", findings.size());
            map.put("qualifications", qualifications.size());
            map.put("invalidQualifications", invalidQualifications.size());
            map.put("materialChunks", materialChunks.size());
            map.put("assets", assets.size());
            map.put("degradedReasons", degradedReasons);
            return map;
        }
    }

    public Pack collect(String tenantId, String projectId, String draftId, String subject,
            String chapterTitle, String brief) {
        String query = (str(chapterTitle) + " " + str(brief)).strip();
        List<Map<String, Object>> baseline = safeClauses(tenantId, projectId);
        List<Map<String, Object>> relevantClauses = rankClauses(baseline, query);
        List<Map<String, Object>> openFindings = safeFindings(tenantId, projectId, subject);
        List<Map<String, Object>> kbChunks = new ArrayList<>();
        List<String> degraded = new ArrayList<>();
        if (knowledgeProps != null && knowledgeProps.transportConfigured() && knowledge != null) {
            try {
                QueryResponse response = knowledge.queryForTool(tenantId,
                        draftId == null || draftId.isBlank() ? "bid-writing" : "bid-writing-" + draftId,
                        new QueryRequest(knowledgeProps.projectId(), cut(query, 1000), null, "hybrid",
                                props.maxKbChunks(), 0, null, null, null, null, null, null));
                if (response != null && response.chunks() != null) {
                    for (KnowledgeChunk chunk : response.chunks()) {
                        if (chunk == null || chunk.content() == null || chunk.content().isBlank()) {
                            continue;
                        }
                        Map<String, Object> item = new LinkedHashMap<>();
                        item.put("documentName", chunk.documentName());
                        item.put("content", cut(chunk.content().strip(), CHUNK_CUT));
                        item.put("score", chunk.rankScore() != null ? chunk.rankScore() : chunk.retrievalScore());
                        kbChunks.add(item);
                    }
                }
            } catch (RuntimeException e) {
                degraded.add("千帆知识库检索降级：" + shortMessage(e));
            }
        } else {
            degraded.add("未配置千帆知识库 OpenAPI（仅使用条款底账与项目事实）");
        }
        List<Map<String, Object>> qualifications = new ArrayList<>();
        List<Map<String, Object>> invalidQualifications = new ArrayList<>();
        safeQualifications(tenantId, subject, LocalDate.now(), qualifications, invalidQualifications);
        List<Map<String, Object>> materialChunks = safeMaterialChunks(tenantId, subject, query);
        List<Map<String, Object>> assets = List.of();
        return new Pack(relevantClauses, kbChunks, openFindings, degraded, qualifications,
                materialChunks, invalidQualifications, assets);
    }

    /** 内部资料/资质证据：只纳入当前投标人，过期/失效证书单独列出且不作为有效资质。 */
    private void safeQualifications(String tenantId, String subject, LocalDate today,
            List<Map<String, Object>> valid, List<Map<String, Object>> invalid) {
        if (materials == null || subject == null || subject.isBlank()) {
            return;
        }
        try {
            List<Qualification> rows = materials.listQualifications(tenantId, subject);
            if (rows == null) {
                return;
            }
            for (Qualification q : rows) {
                if (q == null) {
                    continue;
                }
                boolean effective = SupplierMaterialTypes.isEffective(q.status(), q.validFrom(), q.validTo(), today);
                String effectiveStatus = SupplierMaterialTypes.effectiveStatus(
                        q.status(), q.validFrom(), q.validTo(), today);
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("qualificationId", q.qualificationId());
                item.put("materialType", q.materialType());
                item.put("materialTypeLabel", SupplierMaterialTypes.typeLabel(q.materialType()));
                item.put("name", cut(q.name(), 160));
                item.put("certNo", nullToEmpty(q.certNo()));
                item.put("issuer", nullToEmpty(q.issuer()));
                item.put("levelOrScope", cut(nullToEmpty(q.levelOrScope()), 160));
                item.put("validFrom", q.validFrom() == null ? "" : q.validFrom().toString());
                item.put("validTo", q.validTo() == null ? "" : q.validTo().toString());
                item.put("status", q.status());
                item.put("effectiveStatus", effectiveStatus);
                item.put("validityLabel", SupplierMaterialTypes.validityLabel(
                        q.status(), q.validFrom(), q.validTo(), today));
                item.put("sourceMaterialId", nullToEmpty(q.sourceMaterialId()));
                if (effective) {
                    item.put("source", "supplier_qualification");
                    valid.add(item);
                } else if (!"draft".equals(q.status())) {
                    item.put("reason", !"active".equals(q.status())
                            ? SupplierMaterialTypes.statusLabel(effectiveStatus)
                            : "已过有效期");
                    item.put("source", "supplier_qualification");
                    invalid.add(item);
                }
            }
        } catch (RuntimeException ignored) {
            // 资料库不可用时证据包降级为空集，不阻断章节生成
        }
    }

    private List<Map<String, Object>> safeMaterialChunks(String tenantId, String subject, String query) {
        if (materials == null || subject == null || subject.isBlank()) {
            return List.of();
        }
        try {
            List<Chunk> chunks = materials.listChunksForEvidence(tenantId, subject, MATERIAL_CHUNK_SCAN);
            if (chunks == null || chunks.isEmpty()) {
                return List.of();
            }
            Set<String> tokens = bigrams(query);
            List<Map.Entry<Integer, Chunk>> scored = new ArrayList<>();
            for (int i = 0; i < chunks.size(); i++) {
                Chunk chunk = chunks.get(i);
                if (chunk == null || chunk.text() == null || chunk.text().isBlank()) {
                    continue;
                }
                int overlap = 0;
                for (String token : bigrams(chunk.materialTitle() + " " + str(chunk.locator()) + " " + chunk.text())) {
                    if (tokens.contains(token)) {
                        overlap++;
                    }
                }
                // 标题/类型命中加权，未命中的靠前块作为兜底候选
                int score = overlap * 10 + Math.max(0, 20 - i);
                scored.add(Map.entry(score, chunk));
            }
            scored.sort(Comparator.<Map.Entry<Integer, Chunk>>comparingInt(Map.Entry::getKey).reversed());
            List<Map<String, Object>> out = new ArrayList<>();
            int limit = Math.min(MATERIAL_CHUNK_LIMIT, scored.size());
            for (int i = 0; i < limit; i++) {
                Chunk c = scored.get(i).getValue();
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("materialId", c.materialId());
                item.put("materialType", c.materialType());
                item.put("materialTypeLabel", SupplierMaterialTypes.typeLabel(c.materialType()));
                item.put("title", cut(c.materialTitle(), 120));
                item.put("filename", c.filename());
                item.put("locator", cut(nullToEmpty(c.locator()), 160));
                item.put("content", cut(c.text().strip(), MATERIAL_CHUNK_CUT));
                item.put("kbDocumentId", nullToEmpty(c.kbDocumentId()));
                item.put("source", "supplier_material");
                out.add(item);
            }
            return out;
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    private List<Map<String, Object>> safeClauses(String tenantId, String projectId) {
        if (clauses == null) {
            return List.of();
        }
        try {
            List<Map<String, Object>> rows = clauses.listBaseline(tenantId, projectId, null, CLAUSE_LIMIT);
            return rows == null ? List.of() : rows;
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    private List<Map<String, Object>> safeFindings(String tenantId, String projectId, String subject) {
        if (findings == null) {
            return List.of();
        }
        try {
            List<Map<String, Object>> rows = findings.list(tenantId, projectId, null, null, null, null,
                    "open", subject, null, FINDING_LIMIT);
            if (rows == null) {
                return List.of();
            }
            List<Map<String, Object>> out = new ArrayList<>();
            for (Map<String, Object> row : rows) {
                String verdict = str(row.get("verdict"));
                if ("supported".equals(verdict) || "not_applicable".equals(verdict)) {
                    continue;
                }
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("checkCode", row.get("checkCode"));
                item.put("verdict", verdict);
                item.put("severity", row.get("severity"));
                item.put("suggestion", cut(str(row.get("suggestion")), 300));
                out.add(item);
                if (out.size() >= 6) {
                    break;
                }
            }
            return out;
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    private List<Map<String, Object>> rankClauses(List<Map<String, Object>> baseline, String query) {
        if (baseline.isEmpty()) {
            return List.of();
        }
        Set<String> tokens = bigrams(query);
        List<Map.Entry<Integer, Map<String, Object>>> scored = new ArrayList<>();
        for (int i = 0; i < baseline.size(); i++) {
            Map<String, Object> clause = baseline.get(i);
            String text = str(clause.get("title")) + " " + str(clause.get("body"));
            int overlap = 0;
            for (String token : bigrams(text)) {
                if (tokens.contains(token)) {
                    overlap++;
                }
            }
            int score = overlap * 10 + (str(clause.get("category")).equals("disqualify") ? 4 : 0);
            scored.add(Map.entry(score, clause));
        }
        scored.sort(Comparator.<Map.Entry<Integer, Map<String, Object>>>comparingInt(Map.Entry::getKey)
                .reversed());
        List<Map<String, Object>> out = new ArrayList<>();
        int limit = Math.min(props.maxClauses(), scored.size());
        for (int i = 0; i < limit; i++) {
            Map<String, Object> c = scored.get(i).getValue();
            String body = cut(str(c.get("body")), 320);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("clauseId", c.get("clauseId"));
            item.put("code", c.get("code"));
            item.put("category", c.get("category"));
            item.put("categoryLabel", com.inloe.poc.bid.BidConstants.CATEGORY_LABELS.getOrDefault(
                    str(c.get("category")), str(c.get("category"))));
            item.put("title", cut(str(c.get("title")), 120));
            item.put("body", body);
            item.put("locator", c.get("locator"));
            out.add(item);
        }
        return out;
    }

    public static Set<String> bigrams(String text) {
        String clean = text == null ? "" : text.replaceAll("\\s+", "");
        Set<String> out = new LinkedHashSet<>();
        for (int i = 0; i + 2 <= clean.length(); i++) {
            String gram = clean.substring(i, i + 2);
            if (!gram.isBlank()) {
                out.add(gram);
            }
        }
        return out;
    }

    private static String shortMessage(Throwable e) {
        String message = e.getMessage();
        return cut(message == null || message.isBlank() ? e.getClass().getSimpleName() : message, 180);
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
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
}
