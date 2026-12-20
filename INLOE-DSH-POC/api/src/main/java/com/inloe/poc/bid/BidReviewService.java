package com.inloe.poc.bid;

import com.inloe.poc.bid.bidder.BidBidderDetector;
import com.inloe.poc.bid.response.BidEvidenceBlock;
import com.inloe.poc.bid.response.BidResponseJudge;
import com.inloe.poc.bid.score.BidScoreSheet;
import com.inloe.poc.bid.tools.BidToolException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 评标侧作业：投标人成套汇总/识别/补标，对照评判出五档结论，以及结论复核。
 * 前提口径与 zc 一致：招标侧先有启用条款，投标侧先解析且登记了同一投标人全称。
 */
@Service
public class BidReviewService {

    private static final int DOC_SCAN_LIMIT = 200;
    private static final int EVIDENCE_LIMIT = 6000;
    private static final int CLAUSE_BODY_CUT = 600;
    private static final int RISK_EVIDENCE_CUT = 300;

    private final BidDocumentRepository documents;
    private final BidBlockStore blocks;
    private final BidClauseStore clauses;
    private final BidFindingStore findings;

    public BidReviewService(BidDocumentRepository documents, BidBlockStore blocks,
            BidClauseStore clauses, BidFindingStore findings) {
        this.documents = documents;
        this.blocks = blocks;
        this.clauses = clauses;
        this.findings = findings;
    }

    public Map<String, Object> bidderList(String tenantId, String projectId) {
        List<Map<String, Object>> bidders = new ArrayList<>();
        for (Map<String, Object> row : documents.listBidders(tenantId, projectId)) {
            long parsed = number(row.get("parsed"));
            long categorized = number(row.get("categorized"));
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("subject", row.get("subject"));
            item.put("docCount", number(row.get("doc_count")));
            item.put("documentIds", split((String) row.get("document_ids")));
            item.put("stored", number(row.get("stored_count")));
            item.put("parsed", parsed);
            item.put("categorized", categorized);
            item.put("failed", number(row.get("failed")));
            item.put("blocks", number(row.get("blocks")));
            item.put("ready", parsed + categorized > 0);
            bidders.add(item);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("bidders", bidders);
        result.put("hint", bidders.isEmpty()
                ? "还没有登记带投标人的投标文件（bid/boq 且填写 subject）"
                : "可对任一投标人调用 inloe_bid_response_check 出五档结论");
        return result;
    }

    public Map<String, Object> bidderDetect(String tenantId, String projectId, String documentId, int limit) {
        List<BidDocumentView> all = documents.list(tenantId, projectId, null, null, DOC_SCAN_LIMIT);
        List<BidDocumentView> docs;
        if (documentId != null && !documentId.isBlank()) {
            BidDocumentView doc = documents.find(tenantId, projectId, documentId)
                    .orElseThrow(() -> BidToolException.documentNotFound(documentId));
            if (!bidLike(doc.kind())) {
                throw BidToolException.badParam("本工具只认投标文件的投标人：" + doc.filename()
                        + " 是" + kindLabel(doc.kind()) + "，招标侧的 subject 会把归套口径带偏");
            }
            docs = List.of(doc);
        } else {
            docs = all.stream().filter(d -> bidLike(d.kind())).toList();
            if (docs.isEmpty()) {
                throw BidToolException.badParam("项目里没有投标文件（kind=bid/boq）：先登记投标文件再识别");
            }
        }

        Set<String> tenderNames = new LinkedHashSet<>();
        List<Map<String, Object>> tenderBlocks = blocks.textsForKinds(tenantId, projectId,
                List.of("tender", "addendum", "clarify"), limit);
        for (Map<String, Object> block : tenderBlocks) {
            tenderNames.addAll(BidBidderDetector.orgNames((String) block.get("text")));
        }

        List<Map<String, Object>> rows = new ArrayList<>();
        for (BidDocumentView doc : docs) {
            List<BidBidderDetector.Block> docBlocks = new ArrayList<>();
            for (var b : blocks.listForCategorize(tenantId, projectId, doc.documentId(), limit)) {
                docBlocks.add(new BidBidderDetector.Block(b.seq(), b.kind(), b.text(), b.chapter(),
                        b.page(), b.locator()));
            }
            rows.add(BidBidderDetector.detect(
                    new BidBidderDetector.Document(doc.documentId(), doc.filename(), doc.kind(), doc.subject()),
                    docBlocks, tenderNames, null));
        }

        Map<String, List<String>> groups = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            Object suggested = row.get("suggested");
            if (suggested != null) {
                groups.computeIfAbsent((String) suggested, k -> new ArrayList<>())
                        .add((String) row.get("name"));
            }
        }
        List<Map<String, Object>> sameGroups = new ArrayList<>();
        for (Map.Entry<String, List<String>> e : groups.entrySet()) {
            if (e.getValue().size() > 1) {
                sameGroups.add(Map.of("subject", e.getKey(), "documents", e.getValue()));
            }
        }
        List<String> named = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            if (row.get("suggested") != null) {
                named.add((String) row.get("suggested"));
            }
        }
        String hint;
        if (named.isEmpty()) {
            hint = "原文与文件名里都没认出机构名，需人工填写投标人全称";
        } else {
            Set<String> uniq = new java.util.TreeSet<>(named);
            hint = "识别到 " + named.size() + "/" + rows.size() + " 份文件的投标人："
                    + String.join("、", uniq)
                    + "。确认后写 subject（同一公司每册填同一个全称），再跑对照评判";
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("projectId", projectId);
        result.put("documents", rows);
        result.put("sameBidderGroups", sameGroups);
        result.put("hint", hint);
        return result;
    }

    public Map<String, Object> setSubject(String tenantId, String projectId, String documentId, String subject) {
        String clean = subject == null ? "" : subject.strip();
        if (clean.isEmpty()) {
            throw BidToolException.badParam("subject（投标人全称）不能为空");
        }
        BidDocumentView doc = documents.find(tenantId, projectId, documentId)
                .orElseThrow(() -> BidToolException.documentNotFound(documentId));
        if (!bidLike(doc.kind())) {
            throw BidToolException.badParam("只有投标文件/投标清单需要标投标人，当前类型是 "
                    + kindLabel(doc.kind()));
        }
        if (documents.setSubject(tenantId, projectId, documentId, clean) == 0) {
            throw BidToolException.documentNotFound(documentId);
        }
        long same = documents.countBySubject(tenantId, projectId, clean, doc.kind());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("documentId", documentId);
        result.put("name", doc.filename());
        result.put("kind", doc.kind());
        result.put("subject", clean);
        result.put("subjectDocs", same);
        result.put("hint", "该投标人本项目下共 " + same
                + " 册；投标侧不用归口，直接跑对照评判出五档结论");
        return result;
    }

    @Transactional
    public Map<String, Object> responseCheck(String tenantId, String projectId, String subject,
            String category, boolean keepReviewed, int limit) {
        String clean = subject == null ? "" : subject.strip();
        if (clean.isEmpty()) {
            throw BidToolException.badParam("必须指定投标人（subject）：评判按公司聚合成套投标文件出结论，"
                    + "不是逐份文件各判一遍");
        }
        List<BidDocumentView> pool = new ArrayList<>();
        for (BidDocumentView d : documents.listBySubject(tenantId, projectId, clean, DOC_SCAN_LIMIT)) {
            if (bidLike(d.kind())) {
                pool.add(d);
            }
        }
        if (pool.isEmpty()) {
            throw BidToolException.badParam("项目里没有「" + clean + "」的投标文件：登记时 kind 选投标文件、"
                    + "subject 填该公司全称");
        }
        List<BidDocumentView> usable = pool.stream()
                .filter(d -> "PARSED".equalsIgnoreCase(d.parseStatus()))
                .toList();
        if (usable.isEmpty()) {
            throw BidToolException.badParam("「" + clean + "」的 " + pool.size()
                    + " 份投标文件都还没解析成功，先跑 inloe_bid_document_parse");
        }

        List<Map<String, Object>> baseline = clauses.listBaseline(tenantId, projectId, category, limit);
        if (baseline.isEmpty()) {
            throw BidToolException.badParam("没有可对照的招标条款：先对招标文件跑 inloe_bid_clause_extract"
                    + "（并确认条款处于启用状态）");
        }

        List<String> ids = usable.stream().map(BidDocumentView::documentId).toList();
        List<BidEvidenceBlock> evidence = blocks.listForResponse(tenantId, projectId, ids, EVIDENCE_LIMIT);
        if (evidence.isEmpty()) {
            throw BidToolException.parseEmpty("「" + clean + "」的 " + usable.size()
                    + " 份投标文件解析出 0 个文本块，拿不到任何证据：这类文件多半是扫描件/图片型 PDF"
                    + "（没有文字层）。请导出带文字层的 PDF 或 docx 重新上传解析后再评判；"
                    + "文本层为空时不写结论，免得整套标书全刷成「证据不足待确认」");
        }

        Map<String, String> docNames = new LinkedHashMap<>();
        for (BidDocumentView d : usable) {
            docNames.put(d.documentId(), d.filename());
        }
        List<Map<String, Object>> items = BidPrecheckPolicy.enrichClauseFindings(
                BidResponseJudge.checkBidder(baseline, evidence, docNames, clean), baseline);
        List<Map<String, Object>> docIssues = BidPrecheckPolicy.documentAvailabilityFindings(pool, clean);
        List<Map<String, Object>> allItems = new ArrayList<>(items);
        allItems.addAll(docIssues);
        int removed = findings.resetFindings(tenantId, projectId, BidPrecheckPolicy.CHECK_CLAUSE_RESPONSE,
                clean, !keepReviewed);
        removed += findings.resetFindings(tenantId, projectId, BidPrecheckPolicy.CHECK_DOC_AVAILABILITY,
                clean, !keepReviewed);
        findings.addFindings(tenantId, projectId, allItems);

        Map<String, Map<String, Object>> clauseMap = new LinkedHashMap<>();
        for (Map<String, Object> clause : baseline) {
            clauseMap.put(String.valueOf(clause.get("clauseId")), clause);
        }
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (Map<String, Object> item : items) {
            counts.merge((String) item.get("verdict"), 1, Integer::sum);
        }
        List<Map<String, Object>> byVerdict = new ArrayList<>();
        for (String v : BidConstants.VERDICTS) {
            byVerdict.add(Map.of("verdict", v, "label", BidConstants.VERDICT_LABELS.get(v),
                    "count", counts.getOrDefault(v, 0)));
        }
        int scored = 0;
        for (String v : List.of("supported", "violated", "suspect", "insufficient")) {
            scored += counts.getOrDefault(v, 0);
        }
        List<Map<String, Object>> bySeverity = BidPrecheckPolicy.bySeverity(allItems);

        List<Map<String, Object>> risk = new ArrayList<>();
        List<Map<String, Object>> ordered = new ArrayList<>(allItems);
        ordered.sort(java.util.Comparator.comparingInt(
                item -> severityRank(str(item.get("severity")))));
        for (Map<String, Object> item : ordered) {
            String verdict = str(item.get("verdict"));
            if (BidPrecheckPolicy.isIssue(verdict) && risk.size() < 20) {
                Map<String, Object> clause = clauseMap.get(str(item.get("clauseId")));
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("checkCode", item.get("checkCode"));
                row.put("clauseId", item.get("clauseId"));
                row.put("documentId", item.get("documentId"));
                row.put("clauseTitle", clause == null ? null : clause.get("title"));
                row.put("category", item.get("category"));
                row.put("categoryLabel", BidConstants.CATEGORY_LABELS.getOrDefault(
                        str(item.get("category")), str(item.get("category"))));
                row.put("severity", item.get("severity"));
                row.put("severityLabel", BidPrecheckPolicy.severityLabel(str(item.get("severity"))));
                row.put("verdict", verdict);
                row.put("verdictLabel", BidConstants.VERDICT_LABELS.get(verdict));
                row.put("evidence", cut(str(item.get("evidence")), RISK_EVIDENCE_CUT));
                row.put("suggestion", item.get("suggestion"));
                risk.add(row);
            }
        }

        List<Map<String, Object>> docsOut = new ArrayList<>();
        for (BidDocumentView d : pool) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("documentId", d.documentId());
            row.put("name", d.filename());
            row.put("kind", d.kind());
            row.put("parseStatus", d.parseStatus());
            docsOut.add(row);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("subject", clean);
        result.put("documents", docsOut);
        result.put("evidenceBlocks", evidence.size());
        result.put("clausesChecked", items.size());
        result.put("byVerdict", byVerdict);
        result.put("bySeverity", bySeverity);
        result.put("scored", scored);
        result.put("removedPrevious", removed);
        result.put("documentIssues", docIssues.size());
        result.put("riskItems", risk);
        result.put("method", BidResponseJudge.METHOD + "；严重度按归口类别映射，附修改建议");
        result.put("hint", "结论已按投标人写入统一 finding（check_code=A05/P01，含严重度与修改建议）；"
                + "「证据不足待确认」占多数是文本层口径的正常结果，需人工按目录核对扫描件与另册附件");
        return result;
    }

    /** 评分项辅助表：识别满分、定位证据、给出人工赋分提示；不落库、不自动给分。 */
    public Map<String, Object> scoreSheet(String tenantId, String projectId, String subject, int limit) {
        String clean = subject == null ? "" : subject.strip();
        if (clean.isEmpty()) {
            throw BidToolException.badParam("必须指定投标人（subject）：评分测算按公司聚合成套投标文件");
        }
        List<BidDocumentView> pool = new ArrayList<>();
        for (BidDocumentView d : documents.listBySubject(tenantId, projectId, clean, DOC_SCAN_LIMIT)) {
            if (bidLike(d.kind())) {
                pool.add(d);
            }
        }
        if (pool.isEmpty()) {
            throw BidToolException.badParam("项目里没有「" + clean + "」的投标文件：登记时 kind 选投标文件、"
                    + "subject 填该公司全称");
        }
        List<BidDocumentView> usable = pool.stream()
                .filter(d -> "PARSED".equalsIgnoreCase(d.parseStatus()))
                .toList();
        if (usable.isEmpty()) {
            throw BidToolException.badParam("「" + clean + "」的 " + pool.size()
                    + " 份投标文件都还没解析成功，先跑 inloe_bid_document_parse");
        }
        List<Map<String, Object>> scoring = clauses.listBaseline(tenantId, projectId, "scoring", limit);
        if (scoring.isEmpty()) {
            throw BidToolException.badParam("没有启用的评分项条款：先对招标文件跑 inloe_bid_clause_extract，"
                    + "并在条款归口把评分办法相关条款归到「评分项」且启用");
        }
        List<String> ids = usable.stream().map(BidDocumentView::documentId).toList();
        List<BidEvidenceBlock> evidence = blocks.listForResponse(tenantId, projectId, ids, EVIDENCE_LIMIT);
        if (evidence.isEmpty()) {
            throw BidToolException.parseEmpty("「" + clean + "」的 " + usable.size()
                    + " 份投标文件解析出 0 个文本块，拿不到证据：这类文件多半是扫描件/图片型 PDF。"
                    + "请导出带文字层的文件重新上传后再做评分测算");
        }
        Map<String, String> docNames = new LinkedHashMap<>();
        for (BidDocumentView d : usable) {
            docNames.put(d.documentId(), d.filename());
        }
        List<Map<String, Object>> items = BidScoreSheet.sheet(scoring, evidence, docNames, clean);
        items.sort(java.util.Comparator.comparing(item -> item.get("maxScore") == null));

        int withMax = 0;
        int supported = 0;
        int ranking = 0;
        int missing = 0;
        double totalMax = 0;
        for (Map<String, Object> item : items) {
            if (item.get("maxScore") instanceof Number n) {
                withMax++;
                totalMax += n.doubleValue();
            }
            if ("supported".equals(item.get("verdict"))) {
                supported++;
            }
            if (Boolean.TRUE.equals(item.get("ranking"))) {
                ranking++;
            }
            if ("insufficient".equals(item.get("verdict"))) {
                missing++;
            }
        }

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("items", items.size());
        summary.put("withMaxScore", withMax);
        summary.put("totalMaxScore", totalMax == Math.rint(totalMax)
                ? String.valueOf((long) totalMax) : String.valueOf(totalMax));
        summary.put("evidenceHits", supported);
        summary.put("rankingItems", ranking);
        summary.put("noEvidence", missing);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("subject", clean);
        result.put("documents", usable.size());
        result.put("evidenceBlocks", evidence.size());
        result.put("items", items);
        result.put("summary", summary);
        result.put("method", BidScoreSheet.METHOD);
        result.put("hint", "本表只识别满分并定位文本层证据，不自动赋分；排序／报价类需多家有效投标同场计算。"
                + "未识别分值的条目多为评审规则或资格条目，建议在「条款归口」复核类别后再测算。");
        return result;
    }

    public Map<String, Object> addFinding(String tenantId, String projectId, Map<String, Object> params) {        Map<String, Object> item = new LinkedHashMap<>();
        item.put("checkCode", params.get("checkCode"));
        item.put("verdict", params.get("verdict"));
        Object severity = params.get("severity");
        Object suggestion = params.get("suggestion");
        item.put("severity", severity == null || String.valueOf(severity).isBlank()
                ? "MEDIUM" : severity);
        item.put("suggestion", suggestion);
        item.put("clauseId", params.get("clauseId"));
        item.put("documentId", params.get("documentId"));
        item.put("subject", params.get("subject"));
        item.put("level", params.get("level"));
        item.put("confidence", params.get("confidence"));
        item.put("evidence", params.get("evidence"));
        item.put("method", params.get("method"));
        item.put("ruleRef", params.get("ruleRef"));
        item.put("limitation", params.get("limitation"));
        item.put("chainId", params.get("chainId"));
        String findingId;
        try {
            findingId = findings.addFinding(tenantId, projectId, item);
        } catch (IllegalArgumentException e) {
            throw BidToolException.badParam(e.getMessage());
        }
        Map<String, Object> saved = findings.find(tenantId, projectId, findingId)
                .orElseThrow(() -> BidToolException.failed("结论写入后读取失败：" + findingId));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("findingId", findingId);
        result.put("finding", saved);
        return result;
    }

    public Map<String, Object> listFindings(String tenantId, String projectId, String checkCode,
            String clauseId, String verdict, String chainId, String status, String subject,
            String documentId, int limit) {
        List<Map<String, Object>> rows = findings.list(tenantId, projectId, checkCode, clauseId, verdict,
                chainId, status, subject, documentId, limit);
        List<String> clauseIds = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            Object id = row.get("clauseId");
            if (id != null && !String.valueOf(id).isBlank()) {
                clauseIds.add((String) id);
            }
        }
        Map<String, Map<String, Object>> clauseMap = clauses.findByIds(tenantId, projectId, clauseIds);
        for (Map<String, Object> row : rows) {
            Object id = row.get("clauseId");
            Map<String, Object> c = id == null ? null : clauseMap.get(String.valueOf(id));
            if (c != null) {
                row.put("clauseCode", c.get("code"));
                row.put("clauseTitle", c.get("title"));
                row.put("clauseBody", cut((String) c.get("body"), CLAUSE_BODY_CUT));
                row.put("category", c.get("category"));
                row.put("locator", c.get("locator"));
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("findings", rows);
        result.put("summary", findings.summary(tenantId, projectId));
        return result;
    }

    public Map<String, Object> reviewFinding(String tenantId, String findingId, String status,
            String reviewer, String reviewNote) {
        boolean ok;
        try {
            ok = findings.review(tenantId, findingId, status, reviewer, reviewNote);
        } catch (IllegalArgumentException e) {
            throw BidToolException.badParam(e.getMessage());
        }
        if (!ok) {
            throw BidToolException.findingNotFound(findingId);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("findingId", findingId);
        result.put("status", status);
        return result;
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static int severityRank(String severity) {
        int idx = BidConstants.SEVERITIES.indexOf(severity);
        return idx < 0 ? BidConstants.SEVERITIES.size() : idx;
    }

    private static boolean bidLike(String kind) {
        return "bid".equals(kind) || "boq".equals(kind);
    }

    private static String kindLabel(String kind) {
        int idx = BidConstants.DOC_KINDS.indexOf(kind);
        return idx < 0 ? kind : BidConstants.DOC_KIND_LABELS.get(idx);
    }

    private static long number(Object value) {
        return value instanceof Number n ? n.longValue() : 0L;
    }

    private static List<String> split(String joined) {
        List<String> out = new ArrayList<>();
        if (joined == null) {
            return out;
        }
        for (String part : joined.split(",")) {
            if (!part.isBlank()) {
                out.add(part);
            }
        }
        return out;
    }

    private static String cut(String text, int limit) {
        if (text == null) {
            return null;
        }
        return text.codePointCount(0, text.length()) <= limit ? text
                : text.substring(0, text.offsetByCodePoints(0, limit));
    }
}
