package com.inloe.poc.bid;

import com.inloe.poc.bid.clause.BidClauseBlock;
import com.inloe.poc.bid.clause.BidClauseClassifier;
import com.inloe.poc.bid.clause.BidClauseDraft;
import com.inloe.poc.bid.clause.BidModelAssist;
import com.inloe.poc.bid.clause.BidThemeIndexer;
import com.inloe.poc.bid.tools.BidToolException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * 归口索引服务：十类要求归口（R01）+ 主题双维索引（R03）。
 * 判定以规则引擎为准；模型只对规则未命中的候选块做消歧，通道失败自动退回纯规则。
 */
@Service
public class BidClauseService {

    private static final int BODY_PREVIEW = 600;
    private static final int BLOCKS_LIMIT = 5000;
    private static final int SAMPLE_TITLE = 60;
    private static final int SAMPLE_RULE = 120;

    private final BidDocumentRepository documents;
    private final BidBlockStore blocks;
    private final BidClauseStore clauses;
    private final BidModelAssist modelAssist;
    private final BidAnalysisFusionService fusion;

    public BidClauseService(BidDocumentRepository documents, BidBlockStore blocks,
            BidClauseStore clauses) {
        this(documents, blocks, clauses, null, null);
    }

    public BidClauseService(BidDocumentRepository documents, BidBlockStore blocks,
            BidClauseStore clauses, BidModelAssist modelAssist) {
        this(documents, blocks, clauses, modelAssist, null);
    }

    @Autowired
    public BidClauseService(BidDocumentRepository documents, BidBlockStore blocks,
            BidClauseStore clauses, BidModelAssist modelAssist, BidAnalysisFusionService fusion) {
        this.documents = documents;
        this.blocks = blocks;
        this.clauses = clauses;
        this.modelAssist = modelAssist;
        this.fusion = fusion;
    }

    /** 页面加载时自动把最新 AI 分析结果融合进条款归口与条款分布（幂等）。 */
    public void syncAnalysis(String tenantId, String projectId) {
        if (fusion == null) {
            return;
        }
        try {
            fusion.fuseClauses(tenantId, projectId);
        } catch (RuntimeException ignored) {
            // 融合失败不阻塞页面；人工可重新触发分析或归口
        }
    }

    public Map<String, Object> extract(String tenantId, String projectId, String documentId,
            String assist) {
        documents.find(tenantId, projectId, documentId)
                .orElseThrow(() -> BidToolException.documentNotFound(documentId));
        List<BidClauseBlock> source = blocks.listForCategorize(tenantId, projectId, documentId, BLOCKS_LIMIT);
        if (source.isEmpty()) {
            throw BidToolException.parseEmpty("该文档还没有文本块，请先执行文档解析：" + documentId);
        }
        int manualBefore = clauses.countMethod(tenantId, projectId, documentId, "manual");

        List<BidClauseDraft> drafts = new ArrayList<>(BidClauseClassifier.categorize(source));
        int ruleCount = drafts.size();
        BidModelAssist.Outcome outcome = modelAssist == null
                ? BidModelAssist.unavailable(source, assist)
                : modelAssist.assist(tenantId, source, assist);
        drafts.addAll(outcome.clauses());

        int written = clauses.replaceClauses(tenantId, projectId, documentId, drafts);
        long disabled = drafts.stream().filter(d -> !d.enabled()).count();
        double coverage = Math.round(written * 1000.0 / Math.max(1, source.size())) / 10.0;

        List<Map<String, Object>> sample = new ArrayList<>();
        for (BidClauseDraft draft : drafts.subList(0, Math.min(5, drafts.size()))) {
            sample.add(draft.toSample());
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schemaVersion", BidConstants.SCHEMA_VERSION);
        result.put("documentId", documentId);
        result.put("blocksRead", source.size());
        result.put("clausesWritten", written);
        result.put("clausesByRule", ruleCount);
        result.put("clausesByLlm", outcome.clauses().size());
        result.put("clausesEnabled", written - (int) disabled);
        result.put("clausesLowSignal", (int) disabled);
        result.put("manualOverwritten", manualBefore);
        result.put("coverage", coverage);
        result.put("assist", outcome.stats());
        result.put("summary", clauses.categorySummary(tenantId, projectId));
        result.put("sample", sample);
        return result;
    }

    public Map<String, Object> list(String tenantId, String projectId, String category, String theme,
            String documentId, boolean includeDisabled, int limit, int offset) {
        if (category != null && !BidConstants.CATEGORY_CODES.contains(category)) {
            throw BidToolException.badParam("category 须为：" + String.join("/", BidConstants.CATEGORY_CODES));
        }
        if (theme != null && !BidConstants.THEME_CODES.contains(theme)) {
            throw BidToolException.badParam("theme 须为：" + String.join("/", BidConstants.THEME_CODES));
        }
        if (documentId != null && !documentId.isBlank()) {
            requireDocument(tenantId, projectId, documentId);
        }
        List<Map<String, Object>> rows = clauses.list(tenantId, projectId, category, theme, documentId,
                !includeDisabled, limit, offset);
        List<Map<String, Object>> items = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            String body = (String) row.get("body");
            if (body != null && body.codePointCount(0, body.length()) > BODY_PREVIEW) {
                row.put("body", body.substring(0, body.offsetByCodePoints(0, BODY_PREVIEW)) + "…");
                row.put("bodyTruncated", true);
            }
            String cat = (String) row.get("category");
            row.put("categoryLabel", BidConstants.CATEGORY_LABELS.getOrDefault(cat, cat));
            String t = row.get("theme") == null ? BidThemeIndexer.UNCLASSIFIED : (String) row.get("theme");
            row.put("themeLabel", BidConstants.THEME_LABELS.getOrDefault(t, t));
            items.add(row);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schemaVersion", BidConstants.SCHEMA_VERSION);
        result.put("clauses", items);
        result.put("summary", clauses.categorySummary(tenantId, projectId));
        return result;
    }

    public Map<String, Object> update(String tenantId, String clauseId, String category, String theme,
            Boolean enabled, String note) {
        if (category == null && theme == null && enabled == null) {
            throw BidToolException.badParam("至少给出 category / theme / enabled");
        }
        if (category != null && !BidConstants.CATEGORY_CODES.contains(category)) {
            throw BidToolException.badParam("category 须为：" + String.join("/", BidConstants.CATEGORY_CODES));
        }
        if (theme != null && !BidConstants.THEME_CODES.contains(theme)) {
            throw BidToolException.badParam("theme 须为：" + String.join("/", BidConstants.THEME_CODES));
        }
        if (!clauses.update(tenantId, clauseId, category, theme, enabled)) {
            throw BidToolException.clauseNotFound(clauseId);
        }
        List<String> updated = new ArrayList<>();
        if (category != null) {
            updated.add("category");
        }
        if (theme != null) {
            updated.add("theme");
        }
        if (enabled != null) {
            updated.add("enabled");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schemaVersion", BidConstants.SCHEMA_VERSION);
        result.put("clauseId", clauseId);
        result.put("updated", updated);
        result.put("noteRecorded", note != null && !note.isBlank());
        return result;
    }

    public Map<String, Object> indexBuild(String tenantId, String projectId, String documentId,
            boolean includeDisabled, int limit) {
        if (documentId != null && !documentId.isBlank()) {
            requireDocument(tenantId, projectId, documentId);
        }
        List<Map<String, Object>> rows = clauses.list(tenantId, projectId, null, null, documentId,
                !includeDisabled, limit, 0);
        List<Map<String, Object>> pending = new ArrayList<>();
        int manualKept = 0;
        for (Map<String, Object> row : rows) {
            boolean manual = "manual".equals(row.get("method"));
            boolean hasTheme = row.get("theme") != null && !((String) row.get("theme")).isBlank();
            if (manual && hasTheme) {
                manualKept++;
            } else {
                pending.add(row);
            }
        }

        List<Map<String, Object>> indexed = new ArrayList<>(pending.size());
        List<BidClauseStore.IndexRow> writes = new ArrayList<>(pending.size());
        for (Map<String, Object> row : pending) {
            BidThemeIndexer.Assignment assignment = BidThemeIndexer.assign(
                    (String) row.get("title"), (String) row.get("body"),
                    (String) row.get("section"), (String) row.get("chapter"));
            writes.add(new BidClauseStore.IndexRow(
                    (String) row.get("clauseId"), assignment.theme(), assignment.themeRule()));
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("clauseId", row.get("clauseId"));
            item.put("category", row.get("category"));
            item.put("title", row.get("title"));
            item.put("theme", assignment.theme());
            item.put("themeRule", assignment.themeRule());
            indexed.add(item);
        }
        int written = clauses.setIndex(tenantId, writes);

        List<Map<String, Object>> sample = new ArrayList<>();
        for (Map<String, Object> item : indexed.subList(0, Math.min(5, indexed.size()))) {
            Map<String, Object> sampleItem = new LinkedHashMap<>();
            sampleItem.put("clauseId", item.get("clauseId"));
            sampleItem.put("category", item.get("category"));
            sampleItem.put("theme", item.get("theme"));
            sampleItem.put("title", cut((String) item.get("title"), SAMPLE_TITLE));
            sampleItem.put("themeRule", cut((String) item.get("themeRule"), SAMPLE_RULE));
            sample.add(sampleItem);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schemaVersion", BidConstants.SCHEMA_VERSION);
        result.put("projectId", projectId);
        result.put("clausesRead", rows.size());
        result.put("clausesIndexed", written);
        result.put("manualKept", manualKept);
        result.put("matrix", clauses.themeSummary(tenantId, projectId, !includeDisabled));
        result.put("sample", sample);
        return result;
    }

    public Map<String, Object> indexMatrix(String tenantId, String projectId, boolean enabledOnly) {
        Map<String, Object> matrix = clauses.themeSummary(tenantId, projectId, enabledOnly);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schemaVersion", BidConstants.SCHEMA_VERSION);
        result.put("projectId", projectId);
        result.put("themes", matrix.get("themes"));
        result.put("categories", matrix.get("categories"));
        result.put("grandTotal", matrix.get("grandTotal"));
        result.put("clauseSummary", clauses.categorySummary(tenantId, projectId));
        return result;
    }

    private void requireDocument(String tenantId, String projectId, String documentId) {
        documents.find(tenantId, projectId, documentId)
                .orElseThrow(() -> BidToolException.documentNotFound(documentId));
    }

    private static String cut(String text, int max) {
        if (text == null) {
            return null;
        }
        if (text.codePointCount(0, text.length()) <= max) {
            return text;
        }
        return text.substring(0, text.offsetByCodePoints(0, max));
    }
}
