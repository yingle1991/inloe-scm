package com.inloe.poc.bid.writing;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.inloe.poc.bid.BidAnalysisFusionService;
import com.inloe.poc.bid.BidBlockStore;
import com.inloe.poc.bid.BidClauseStore;
import com.inloe.poc.bid.BidConstants;
import com.inloe.poc.bid.BidDocumentRepository;
import com.inloe.poc.bid.BidDocumentView;
import com.inloe.poc.bid.BidProject;
import com.inloe.poc.bid.BidProjectRepository;
import com.inloe.poc.bid.tools.BidToolException;
import com.inloe.poc.bid.writing.BidWritingStore.Chapter;
import com.inloe.poc.bid.writing.BidWritingStore.ChapterDraft;
import com.inloe.poc.bid.writing.BidWritingStore.Draft;
import com.inloe.poc.bid.writing.BidWritingStore.Fact;
import com.inloe.poc.bid.writing.BidWritingStore.Issue;
import com.inloe.poc.bid.writing.BidWritingStore.IssueDraft;
import com.inloe.poc.bid.writing.BidWritingStore.Version;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;

/**
 * 标书撰写服务：初始化草稿（格式优先目录 + 事实底稿）→ 事实确认门禁 → 证据包组装 →
 * 模板章原文复制 / 扩写章模型生成 → 章节版本（编辑/还原/按意见重写）→ 一致性自检与导出。
 */
@Service
public class BidWritingService {

    private static final int DOC_LIMIT = 200;
    private static final int BLOCK_LIMIT = 5000;
    private static final int VERSION_LIMIT = 20;
    private static final int CLAUSE_LIST_LIMIT = 500;
    private static final int PREVIEW_CUT = 220;
    private static final String METHOD = "规则一致性检查 + 招标条款关键词覆盖（复用条款归口底账与事前审核结论）";

    private static final String SYSTEM_PROMPT = """
            你是投标文件撰写专家。请严格按以下要求撰写投标文件章节：
            1. 以投标人（本公司）口吻撰写，称招标人为“采购人/招标人”，禁止使用“我们”“你们”。
            2. 只能使用用户已经确认的事实、招标文件条款和参考资料；不得编造企业资质、业绩、人员姓名、金额、
               证书编号、案例名称。缺少信息时用承诺性表述或“待补充”标注，不得虚构。
            3. 输出 Markdown 正文：以“## 章节标题”开头，内部使用三级/四级标题，建议按“响应要求梳理”
               “实施内容与方法”“保障措施与交付承诺”三大部分组织（可按章节主题调整）。
            4. 内容具体、可执行、紧密结合本项目招标要求与评分点，避免空话套话；正文字数不少于目标字数。
            5. 只输出章节正文，不输出解释、前后缀或代码围栏。
            """;

    private static final List<String> CORE_FACT_KEYS = List.of(
            "project_name", "project_code", "buyer_name", "bidder_name", "project_deadline");

    private final BidDocumentRepository documents;
    private final BidProjectRepository projects;
    private final BidBlockStore blocks;
    private final BidClauseStore clauses;
    private final BidWritingStore store;
    private final BidWritingModel model;
    private final BidWritingEvidence evidence;
    private final BidWritingProperties props;
    private final ObjectMapper json;
    private final BidAnalysisFusionService fusion;

    public BidWritingService(BidDocumentRepository documents, BidProjectRepository projects,
            BidBlockStore blocks, BidClauseStore clauses, BidWritingStore store, BidWritingModel model,
            BidWritingEvidence evidence, BidWritingProperties props, ObjectMapper json) {
        this(documents, projects, blocks, clauses, store, model, evidence, props, json, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public BidWritingService(BidDocumentRepository documents, BidProjectRepository projects,
            BidBlockStore blocks, BidClauseStore clauses, BidWritingStore store, BidWritingModel model,
            BidWritingEvidence evidence, BidWritingProperties props, ObjectMapper json,
            BidAnalysisFusionService fusion) {
        this.documents = documents;
        this.projects = projects;
        this.blocks = blocks;
        this.clauses = clauses;
        this.store = store;
        this.model = model;
        this.evidence = evidence;
        this.props = props;
        this.json = json;
        this.fusion = fusion;
    }

    /** 初始化标书草稿：已有则直接返回；没有则按招标文件格式优先规划目录并生成待确认事实。 */
    public Map<String, Object> prepare(String tenantId, String projectId, String subject,
            String actor, String actorName) {
        String clean = requireSubject(subject);
        BidProject project = projects.find(tenantId, projectId)
                .orElseThrow(() -> BidToolException.projectNotFound(projectId));
        var existing = store.findDraft(tenantId, projectId, clean);
        if (existing.isPresent()) {
            Draft draft = existing.get();
            List<Chapter> chapters = store.listChapters(draft.draftId());
            if (chapters.isEmpty()) {
                BidWritingPlanner.Outline outline = planOutline(tenantId, projectId);
                writeOutline(tenantId, projectId, draft.draftId(), outline);
            }
            syncAnalysisFacts(tenantId, projectId, draft.draftId());
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("created", false);
            out.put("draftId", draft.draftId());
            out.put("subject", clean);
            out.put("title", draft.title());
            return out;
        }
        String title = project.name() + " 投标文件";
        BidWritingPlanner.Outline outline = planOutline(tenantId, projectId);
        Draft draft = store.createDraft(tenantId, projectId, clean, title, outline.source(),
                cut(outline.notes(), 1000), actor, actorName);
        writeOutline(tenantId, projectId, draft.draftId(), outline);
        initFacts(tenantId, projectId, draft.draftId(), project, clean);
        syncAnalysisFacts(tenantId, projectId, draft.draftId());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("created", true);
        out.put("draftId", draft.draftId());
        out.put("subject", clean);
        out.put("title", title);
        out.put("outlineSource", outline.source());
        out.put("outlineNotes", outline.notes());
        out.put("chapters", store.listChapters(draft.draftId()).size());
        out.put("facts", store.listFacts(draft.draftId()).size());
        return out;
    }

    /** 工作台页面视图：草稿、事实、章节与版本、自检问题、条款覆盖汇总。 */
    public Map<String, Object> view(String tenantId, String projectId, String subject) {
        String clean = trim(subject);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("subject", clean == null ? "" : clean);
        List<Map<String, Object>> drafts = new ArrayList<>();
        for (Draft d : store.listDrafts(tenantId, projectId, 50)) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("draftId", d.draftId());
            item.put("subject", d.subject());
            item.put("title", d.title());
            item.put("outlineSource", d.outlineSource());
            item.put("createdByName", d.createdByName());
            item.put("createdAt", d.createdAt());
            drafts.add(item);
        }
        out.put("drafts", drafts);
        if (clean == null) {
            return emptyView(out);
        }
        var found = store.findDraft(tenantId, projectId, clean);
        if (found.isEmpty()) {
            return emptyView(out);
        }
        Draft draft = found.get();
        syncAnalysisFacts(tenantId, projectId, draft.draftId());
        List<Fact> facts = store.listFacts(draft.draftId());
        List<Map<String, Object>> factRows = new ArrayList<>();
        int factsPending = 0;
        int factsConfirmed = 0;
        for (Fact f : facts) {
            if ("pending".equals(f.status())) {
                factsPending++;
            } else if ("confirmed".equals(f.status())) {
                factsConfirmed++;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("factId", f.factId());
            row.put("factKey", f.factKey());
            row.put("factLabel", f.factLabel());
            row.put("factValue", f.factValue() == null ? "" : f.factValue());
            row.put("status", f.status());
            row.put("statusLabel", factStatusLabel(f.status()));
            row.put("source", f.source());
            factRows.add(row);
        }
        List<Map<String, Object>> chapterRows = new ArrayList<>();
        int generated = 0;
        int wordsTotal = 0;
        StringBuilder allText = new StringBuilder();
        List<Chapter> allChapters = store.listChapters(draft.draftId());
        for (int i = 0; i < allChapters.size(); i++) {
            Chapter c = allChapters.get(i);
            Version current = store.findVersion(c.chapterId(), c.currentVersionId()).orElse(null);
            boolean hasContent = current != null && current.content() != null && !current.content().isBlank();
            if (hasContent) {
                generated++;
                wordsTotal += current.wordCount();
                allText.append(current.content()).append('\n');
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("chapterId", c.chapterId());
            row.put("chapterNo", c.sortOrder());
            row.put("title", c.title());
            row.put("chapterType", c.chapterType());
            row.put("typeLabel", "locked_template".equals(c.chapterType()) ? "格式模板章" : "扩写章");
            row.put("sortOrder", c.sortOrder());
            row.put("status", c.status());
            row.put("statusLabel", "generated".equals(c.status()) ? "已生成" : "待生成");
            row.put("targetWords", c.targetWords());
            row.put("brief", c.brief() == null ? "" : c.brief());
            row.put("templateSource", c.templateSource() == null ? "" : c.templateSource());
            row.put("templateLocator", c.templateLocator() == null ? "" : c.templateLocator());
            row.put("templateMissing", "locked_template".equals(c.chapterType())
                    && !BidWritingPlanner.validTemplateText(c.templateSource()));
            row.put("currentVersionId", c.currentVersionId());
            row.put("needsReview", c.needsReview());
            row.put("versionNo", current == null ? null : current.versionNo());
            row.put("wordCount", current == null ? 0 : current.wordCount());
            row.put("content", current == null ? "" : current.content());
            row.put("preview", current == null ? "" : cut(current.content(), PREVIEW_CUT));
            row.put("modelSummary", current == null ? "" : nullToEmpty(current.modelSummary()));
            row.put("changeSource", current == null ? "" : nullToEmpty(current.changeSource()));
            List<Map<String, Object>> versions = new ArrayList<>();
            for (Version v : store.listVersions(c.chapterId(), VERSION_LIMIT)) {
                Map<String, Object> vr = new LinkedHashMap<>();
                vr.put("versionId", v.versionId());
                vr.put("versionNo", v.versionNo());
                vr.put("changeSource", v.changeSource());
                vr.put("changeLabel", changeLabel(v.changeSource()));
                vr.put("wordCount", v.wordCount());
                vr.put("instruction", v.instruction() == null ? "" : v.instruction());
                vr.put("modelSummary", v.modelSummary() == null ? "" : v.modelSummary());
                vr.put("createdBy", v.createdBy() == null ? "" : v.createdBy());
                vr.put("createdAt", v.createdAt());
                vr.put("preview", cut(v.content(), PREVIEW_CUT));
                versions.add(vr);
            }
            row.put("versions", versions);
            chapterRows.add(row);
        }
        List<Map<String, Object>> issueRows = new ArrayList<>();
        for (Issue issue : store.listIssues(draft.draftId())) {
            issueRows.add(issueMap(issue));
        }
        Map<String, Object> coverage = coverage(tenantId, projectId, allText.toString());
        List<Map<String, Object>> uncovered = castList(coverage.remove("uncovered"));
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("chaptersTotal", chapterRows.size());
        summary.put("generated", generated);
        summary.put("planned", chapterRows.size() - generated);
        summary.put("wordsTotal", wordsTotal);
        summary.put("factsTotal", facts.size());
        summary.put("factsConfirmed", factsConfirmed);
        summary.put("factsPending", factsPending);
        summary.put("issuesTotal", issueRows.size());
        summary.put("coveragePct", coverage.get("pct"));
        summary.put("coverageCovered", coverage.get("covered"));
        summary.put("coverageTotal", coverage.get("total"));

        Map<String, Object> draftMap = new LinkedHashMap<>();
        draftMap.put("draftId", draft.draftId());
        draftMap.put("subject", draft.subject());
        draftMap.put("title", draft.title());
        draftMap.put("status", draft.status());
        draftMap.put("outlineSource", draft.outlineSource());
        draftMap.put("outlineSourceLabel", outlineSourceLabel(draft.outlineSource()));
        draftMap.put("outlineNotes", draft.outlineNotes() == null ? "" : draft.outlineNotes());
        draftMap.put("createdByName", draft.createdByName() == null ? "" : draft.createdByName());
        draftMap.put("createdAt", draft.createdAt());

        out.put("hasDraft", true);
        out.put("draft", draftMap);
        out.put("facts", factRows);
        out.put("chapters", chapterRows);
        out.put("issues", issueRows);
        out.put("coverage", coverage);
        out.put("uncoveredClauses", uncovered);
        out.put("summary", summary);
        return out;
    }

    /** 保存单条事实：确认/忽略/改值；也支持新增自定义事实。 */
    public Map<String, Object> saveFact(String tenantId, String projectId, String subject, String factKey,
            String factLabel, String factValue, String status, String actor) {
        Draft draft = requireDraft(tenantId, projectId, subject);
        String key = trim(factKey);
        if (key == null || !key.matches("[A-Za-z0-9_]{2,64}")) {
            throw BidToolException.badParam("事实键须为 2-64 位字母、数字或下划线");
        }
        String st = trim(status) == null ? "confirmed" : trim(status);
        if (!Set.of("pending", "confirmed", "ignored").contains(st)) {
            throw BidToolException.badParam("事实状态须为 pending/confirmed/ignored");
        }
        Fact existing = store.findFact(draft.draftId(), key).orElse(null);
        String label = trim(factLabel);
        if (label == null) {
            label = existing == null ? key : existing.factLabel();
        }
        String value = trim(factValue);
        if ("confirmed".equals(st) && (value == null || value.isEmpty())) {
            throw BidToolException.badParam("确认事实「" + label + "」时必须填写事实值");
        }
        if (value != null && value.length() > 1000) {
            throw BidToolException.badParam("事实值过长（最多 1000 字）");
        }
        store.saveFact(tenantId, projectId, draft.draftId(), key, label, value, st, "人工确认", actor);
        store.touchDraft(tenantId, projectId, draft.draftId());
        Fact saved = store.findFact(draft.draftId(), key)
                .orElseThrow(() -> BidToolException.failed("事实保存后读取失败：" + key));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("saved", true);
        out.put("factKey", saved.factKey());
        out.put("factLabel", saved.factLabel());
        out.put("factValue", saved.factValue());
        out.put("status", saved.status());
        return out;
    }

    /** 生成/重写单章：未确认事实先拦截；模板章仅原文复制，扩写章组装证据包调模型。 */
    public Map<String, Object> generateChapter(String tenantId, String projectId, String subject,
            String chapterId, String instruction, String actor) {
        Draft draft = requireDraft(tenantId, projectId, subject);
        Chapter chapter = requireChapter(draft, chapterId);
        syncAnalysisFacts(tenantId, projectId, draft.draftId());
        List<Fact> facts = store.listFacts(draft.draftId());
        long pending = facts.stream().filter(f -> "pending".equals(f.status())).count();
        if (pending > 0) {
            throw BidToolException.badParam("存在 " + pending
                    + " 项未确认事实：请先在事实确认区确认或忽略后再生成章节");
        }
        String rewrite = trim(instruction);
        if ("locked_template".equals(chapter.chapterType())) {
            if (rewrite != null) {
                throw BidToolException.badParam("格式模板章「" + chapter.title() + "」按招标原文复制，不支持改写");
            }
            if (!BidWritingPlanner.validTemplateText(chapter.templateSource())) {
                throw BidToolException.badParam("格式模板章「" + chapter.title()
                        + "」缺少招标文件原始模板正文：请补充招标文件格式章节后重试，或人工填写正文");
            }
            String content = "## " + chapter.title() + "\n\n" + chapter.templateSource().strip();
            int words = countWords(content);
            Map<String, Object> evidenceMap = new LinkedHashMap<>();
            evidenceMap.put("template", true);
            evidenceMap.put("locator", chapter.templateLocator());
            Version version = appendVersion(tenantId, projectId, draft, chapter, content, words,
                    jsonText(evidenceMap), "template", "按招标文件原文复制模板章", null, actor);
            store.touchDraft(tenantId, projectId, draft.draftId());
            return generateOut(chapter.chapterId(), version.versionId(), version.versionNo(), words,
                    null, List.of(), 0, 0, 0, 0);
        }
        Version current = store.findVersion(chapter.chapterId(), chapter.currentVersionId()).orElse(null);
        BidWritingEvidence.Pack pack = evidence.collect(tenantId, projectId, draft.draftId(),
                draft.subject(), chapter.title(), chapter.brief());
        String userPrompt = userPrompt(draft, chapter, facts, pack, current, rewrite);
        BidWritingModel.Result result = model.complete(tenantId, SYSTEM_PROMPT, userPrompt);
        String content = normalizeContent(result.content(), chapter.title());
        int words = countWords(content);
        Map<String, Object> evidenceMap = new LinkedHashMap<>(pack.summary());
        evidenceMap.put("provider", result.providerId());
        evidenceMap.put("model", result.model());
        if (rewrite != null) {
            evidenceMap.put("instruction", cut(rewrite, 300));
        }
        String source = rewrite == null ? "generated" : "rewrite";
        Version version = appendVersion(tenantId, projectId, draft, chapter, content, words,
                jsonText(evidenceMap), source, rewrite == null ? "模型生成" : cut(rewrite, 500),
                result.providerId() + "/" + result.model(), actor);
        store.touchDraft(tenantId, projectId, draft.draftId());
        return generateOut(chapter.chapterId(), version.versionId(), version.versionNo(), words,
                result.providerId() + "/" + result.model(), pack.degradedReasons(),
                pack.clauses().size(), pack.kbChunks().size(), pack.qualifications().size(),
                pack.materialChunks().size());
    }

    public Map<String, Object> saveManual(String tenantId, String projectId, String subject,
            String chapterId, String content, String actor) {
        Draft draft = requireDraft(tenantId, projectId, subject);
        Chapter chapter = requireChapter(draft, chapterId);
        String body = content == null ? "" : content.strip();
        if (body.isEmpty()) {
            throw BidToolException.badParam("人工编辑正文不能为空");
        }
        if (body.length() > 300000) {
            throw BidToolException.badParam("单章正文过长（最多 30 万字符）");
        }
        int words = countWords(body);
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("manual", true);
        Version version = appendVersion(tenantId, projectId, draft, chapter, body, words,
                jsonText(meta), "manual_edit", "人工编辑", null, actor);
        store.touchDraft(tenantId, projectId, draft.draftId());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("saved", true);
        out.put("chapterId", chapter.chapterId());
        out.put("versionId", version.versionId());
        out.put("versionNo", version.versionNo());
        out.put("wordCount", words);
        return out;
    }

    public Map<String, Object> restoreVersion(String tenantId, String projectId, String subject,
            String chapterId, String versionId, String actor) {
        Draft draft = requireDraft(tenantId, projectId, subject);
        Chapter chapter = requireChapter(draft, chapterId);
        Version version = store.findVersion(chapterId, versionId)
                .orElseThrow(() -> BidToolException.badParam("章节版本不存在：" + versionId));
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("restoredFromVersion", version.versionNo());
        Version restored = appendVersion(tenantId, projectId, draft, chapter, version.content(),
                version.wordCount(), jsonText(meta), "restore", "还原至 v" + version.versionNo(),
                version.modelSummary(), actor);
        store.touchDraft(tenantId, projectId, draft.draftId());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("restored", true);
        out.put("chapterId", chapterId);
        out.put("versionId", restored.versionId());
        out.put("versionNo", restored.versionNo());
        return out;
    }

    /** 一致性自检：已确认事实覆盖、禁用口吻词/占位符、字数下限、章节缺失与条款覆盖。 */
    public Map<String, Object> checkConsistency(String tenantId, String projectId, String subject) {
        Draft draft = requireDraft(tenantId, projectId, subject);
        List<Fact> facts = store.listFacts(draft.draftId());
        List<Chapter> chapters = store.listChapters(draft.draftId());
        List<IssueDraft> issues = new ArrayList<>();
        StringBuilder allText = new StringBuilder();
        int generated = 0;
        for (Chapter chapter : chapters) {
            Version current = store.findVersion(chapter.chapterId(), chapter.currentVersionId()).orElse(null);
            if (current == null || current.content() == null || current.content().isBlank()) {
                issues.add(new IssueDraft(chapter.chapterId(), "chapter_missing", "HIGH",
                        "章节「" + chapter.title() + "」尚未生成正文", "状态：" + chapter.status()));
                continue;
            }
            generated++;
            String content = current.content();
            allText.append(content).append('\n');
            if (!"locked_template".equals(chapter.chapterType())
                    && current.wordCount() < props.sectionMinWords()) {
                issues.add(new IssueDraft(chapter.chapterId(), "word_count", "LOW",
                        "章节「" + chapter.title() + "」字数 " + current.wordCount()
                                + " 低于建议下限 " + props.sectionMinWords(),
                        "当前版本：v" + current.versionNo()));
            }
            List<String> banned = new ArrayList<>();
            for (String word : List.of("我们", "你们")) {
                if (content.contains(word)) {
                    banned.add(word);
                }
            }
            if (!banned.isEmpty()) {
                issues.add(new IssueDraft(chapter.chapterId(), "term", "MEDIUM",
                        "章节「" + chapter.title() + "」出现禁用口吻词：" + String.join("、", banned),
                        snippet(content, banned.get(0))));
            }
            List<String> placeholders = new ArrayList<>();
            for (String mark : List.of("TODO", "TBD", "待补充", "待填写", "XXX", "xxx", "【待")) {
                if (content.contains(mark)) {
                    placeholders.add(mark);
                }
            }
            if (!placeholders.isEmpty()) {
                issues.add(new IssueDraft(chapter.chapterId(), "placeholder", "MEDIUM",
                        "章节「" + chapter.title() + "」存在未完成占位：" + String.join("、", placeholders),
                        snippet(content, placeholders.get(0))));
            }
        }
        if (generated == 0) {
            throw BidToolException.badParam("尚未生成任何章节正文：请先逐章生成或人工填写后再执行一致性检查");
        }
        String fullText = allText.toString();
        for (Fact fact : facts) {
            if (!"confirmed".equals(fact.status()) || fact.factValue() == null || fact.factValue().isBlank()) {
                continue;
            }
            if (!CORE_FACT_KEYS.contains(fact.factKey()) && !"custom".equals(fact.source())) {
                continue;
            }
            String value = fact.factValue().strip();
            if (value.length() >= 2 && !fullText.contains(value)) {
                issues.add(new IssueDraft(null, "fact_missing", "HIGH",
                        "已确认事实「" + fact.factLabel() + "」未在标书正文中出现", value));
            }
        }
        Map<String, Object> coverage = coverage(tenantId, projectId, fullText);
        List<Map<String, Object>> uncovered = castList(coverage.get("uncovered"));
        for (int i = 0; i < Math.min(12, uncovered.size()); i++) {
            Map<String, Object> row = uncovered.get(i);
            issues.add(new IssueDraft(null, "uncovered_clause", "LOW",
                    "招标要求未在正文命中关键词：" + str(row.get("code")).trim() + " "
                            + cut(str(row.get("title")), 80),
                    cut(str(row.get("locator")), 300)));
        }
        int written = store.replaceIssues(tenantId, projectId, draft.draftId(), issues);
        store.touchDraft(tenantId, projectId, draft.draftId());
        List<Map<String, Object>> rows = new ArrayList<>();
        Map<String, Integer> bySeverity = new LinkedHashMap<>();
        bySeverity.put("HIGH", 0);
        bySeverity.put("MEDIUM", 0);
        bySeverity.put("LOW", 0);
        Map<String, Integer> byType = new LinkedHashMap<>();
        for (Issue issue : store.listIssues(draft.draftId())) {
            rows.add(issueMap(issue));
            bySeverity.merge(issue.severity(), 1, Integer::sum);
            byType.merge(issue.issueType(), 1, Integer::sum);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("checkedAt", Instant.now().toString());
        out.put("issuesTotal", written);
        out.put("bySeverity", bySeverity);
        out.put("byType", byType);
        out.put("issues", rows);
        out.put("coverage", coverage);
        return out;
    }

    public Map<String, Object> report(String tenantId, String projectId, String subject) {
        String clean = requireSubject(subject);
        Map<String, Object> view = view(tenantId, projectId, clean);
        if (!Boolean.TRUE.equals(view.get("hasDraft"))) {
            throw BidToolException.badParam("尚未初始化「" + clean + "」的标书草稿");
        }
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("subject", clean);
        report.put("projectId", projectId);
        report.put("generatedAt", Instant.now().toString().replace('T', ' '));
        report.put("method", METHOD);
        report.put("disclaimer", "模型生成内容与规则自检结果仅供参考；企业资质、业绩、人员、金额等事实须由投标人确认后以原件为准。");
        report.put("summary", view.get("summary"));
        report.put("draft", view.get("draft"));
        report.put("facts", view.get("facts"));
        report.put("chapters", view.get("chapters"));
        report.put("issues", view.get("issues"));
        report.put("coverage", view.get("coverage"));
        report.put("uncoveredClauses", view.get("uncoveredClauses"));
        return report;
    }

    public String markdown(String tenantId, String projectId, String subject) {
        Draft draft = requireDraft(tenantId, projectId, subject);
        List<Chapter> chapters = store.listChapters(draft.draftId());
        StringBuilder sb = new StringBuilder();
        sb.append("# ").append(draft.title()).append("\n\n");
        sb.append("> 投标人：").append(draft.subject()).append("\n\n");
        int count = 0;
        for (Chapter chapter : chapters) {
            Version current = store.findVersion(chapter.chapterId(), chapter.currentVersionId()).orElse(null);
            if (current == null || current.content() == null || current.content().isBlank()) {
                continue;
            }
            count++;
            sb.append(current.content().strip()).append("\n\n");
        }
        if (count == 0) {
            throw BidToolException.badParam("尚未生成任何章节正文，无法导出标书");
        }
        sb.append("---\n\n生成时间：").append(Instant.now().toString(), 0,
                Math.min(19, Instant.now().toString().length())).append("（INLOE 标书撰写）\n");
        return sb.toString();
    }

    public List<BidWritingDocx.ChapterDoc> exportChapters(String tenantId, String projectId, String subject) {
        Draft draft = requireDraft(tenantId, projectId, subject);
        List<BidWritingDocx.ChapterDoc> docs = new ArrayList<>();
        for (Chapter chapter : store.listChapters(draft.draftId())) {
            Version current = store.findVersion(chapter.chapterId(), chapter.currentVersionId()).orElse(null);
            if (current != null && current.content() != null && !current.content().isBlank()) {
                docs.add(new BidWritingDocx.ChapterDoc(chapter.title(), current.content()));
            }
        }
        if (docs.isEmpty()) {
            throw BidToolException.badParam("尚未生成任何章节正文，无法导出标书");
        }
        return docs;
    }

    public byte[] docx(String tenantId, String projectId, String subject) {
        Draft draft = requireDraft(tenantId, projectId, subject);
        String projectName = projects.findName(tenantId, projectId).orElse(draft.title());
        return BidWritingDocx.build(draft.title(), draft.subject(), projectName,
                exportChapters(tenantId, projectId, subject));
    }

    public String draftTitle(String tenantId, String projectId, String subject) {
        return requireDraft(tenantId, projectId, subject).title();
    }

    private void writeOutline(String tenantId, String projectId, String draftId,
            BidWritingPlanner.Outline outline) {
        List<ChapterDraft> drafts = new ArrayList<>();
        int sort = 1;
        for (BidWritingPlanner.OutlineChapter c : outline.chapters()) {
            drafts.add(new ChapterDraft(c.title(), c.chapterType(), sort++, c.targetWords(), c.brief(),
                    c.templateSource(), c.templateLocator(), c.needsReview()));
        }
        store.insertChapters(tenantId, projectId, draftId, drafts);
    }

    private void syncAnalysisFacts(String tenantId, String projectId, String draftId) {
        if (fusion == null) {
            return;
        }
        try {
            fusion.extractWritingFacts(tenantId, projectId, draftId);
        } catch (RuntimeException ignored) {
            // 融合失败不阻塞标书撰写页面
        }
    }

    private void initFacts(String tenantId, String projectId, String draftId, BidProject project,
            String subject) {
        store.insertFactIfAbsent(tenantId, projectId, draftId, "project_name", "项目名称",
                nullToEmpty(project.name()), "项目登记");
        store.insertFactIfAbsent(tenantId, projectId, draftId, "project_code", "项目编号",
                nullToEmpty(project.code()), "项目登记");
        store.insertFactIfAbsent(tenantId, projectId, draftId, "buyer_name", "采购人/招标人",
                nullToEmpty(project.buyer()), "项目登记");
        store.insertFactIfAbsent(tenantId, projectId, draftId, "bidder_name", "投标人名称",
                subject, "投标文件投标人");
        store.insertFactIfAbsent(tenantId, projectId, draftId, "project_deadline", "投标截止时间",
                project.deadline() == null ? "" : project.deadline().toString().replace('T', ' '),
                "项目登记");
    }

    private BidWritingPlanner.Outline planOutline(String tenantId, String projectId) {
        List<Map<String, Object>> items = new ArrayList<>();
        List<BidDocumentView> docs = new ArrayList<>();
        for (BidDocumentView doc : documents.list(tenantId, projectId, null, null, DOC_LIMIT)) {
            if (Set.of("tender", "addendum", "clarify").contains(doc.kind())
                    && "PARSED".equalsIgnoreCase(doc.parseStatus())) {
                docs.add(doc);
            }
        }
        docs.sort(Comparator.comparingInt(d -> {
            String k = d.kind();
            return "tender".equals(k) ? 0 : "addendum".equals(k) ? 1 : 2;
        }));
        for (BidDocumentView doc : docs) {
            Map<String, Object> page = blocks.query(tenantId, projectId, doc.documentId(), null, null, null,
                    0, BLOCK_LIMIT);
            for (Map<String, Object> b : castList(page.get("blocks"))) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("seq", b.get("seq"));
                row.put("kind", b.get("kind"));
                row.put("level", b.get("level"));
                row.put("text", b.get("text"));
                row.put("chapter", b.get("chapter"));
                row.put("section", b.get("section"));
                row.put("locator", b.get("locator"));
                items.add(row);
            }
        }
        return BidWritingPlanner.plan(items, props.defaultTargetWords(), props.maxChapters());
    }

    private Version appendVersion(String tenantId, String projectId, Draft draft, Chapter chapter,
            String content, int words, String evidenceJson, String changeSource, String instruction,
            String modelSummary, String actor) {
        int versionNo = store.nextVersionNo(chapter.chapterId());
        Version version = store.insertVersion(tenantId, projectId, draft.draftId(), chapter.chapterId(),
                versionNo, content, words, evidenceJson, changeSource, cut(instruction, 500),
                modelSummary, actor);
        store.updateChapterCurrent(tenantId, projectId, chapter.chapterId(), version.versionId(), "generated");
        return version;
    }

    private String userPrompt(Draft draft, Chapter chapter, List<Fact> facts,
            BidWritingEvidence.Pack pack, Version current, String rewrite) {
        StringBuilder sb = new StringBuilder();
        sb.append("标书标题：").append(draft.title()).append('\n');
        sb.append("投标人：").append(draft.subject()).append('\n');
        sb.append("章节标题：").append(chapter.title()).append('\n');
        if (chapter.brief() != null && !chapter.brief().isBlank()) {
            sb.append("写作要点：").append(cut(chapter.brief(), 600)).append('\n');
        }
        sb.append("目标字数：不少于 ")
                .append(Math.max(props.sectionMinWords(), chapter.targetWords() == 0
                        ? props.defaultTargetWords() : chapter.targetWords())).append(" 字\n");
        sb.append("\n已确认事实（仅可使用这些事实，不得编造其他企业信息）：\n");
        int factCount = 0;
        for (Fact f : facts) {
            if ("confirmed".equals(f.status()) && f.factValue() != null && !f.factValue().isBlank()) {
                sb.append("- ").append(f.factLabel()).append("：").append(cut(f.factValue(), 300)).append('\n');
                factCount++;
            }
        }
        if (factCount == 0) {
            sb.append("- （无已确认事实：请使用谨慎承诺性表述，避免具体数字、人员姓名与证照编号）\n");
        }
        if (!pack.clauses().isEmpty()) {
            sb.append("\n招标要求条款（正文须逐条体现响应，不得遗漏关键项）：\n");
            for (Map<String, Object> c : pack.clauses()) {
                String code = str(c.get("code")).trim();
                sb.append("- ").append(code.isEmpty() ? "" : "【" + code + "】")
                        .append("[").append(str(c.get("categoryLabel"))).append("] ")
                        .append(str(c.get("title"))).append("：").append(str(c.get("body")));
                if (c.get("locator") != null && !str(c.get("locator")).isBlank()) {
                    sb.append("（").append(cut(str(c.get("locator")), 100)).append("）");
                }
                sb.append('\n');
            }
        }
        if (!pack.findings().isEmpty()) {
            sb.append("\n事前审核开放问题（行文时注意规避或回应，不得虚构已解决）：\n");
            for (Map<String, Object> f : pack.findings()) {
                sb.append("- [").append(str(f.get("severity"))).append("/").append(str(f.get("checkCode")))
                        .append("] ").append(str(f.get("suggestion"))).append('\n');
            }
        }
        if (!pack.qualifications().isEmpty()) {
            sb.append("\n企业有效资质与资信台账（当前投标人主体；证书编号/有效期/发证机关必须以此为准，不得编造）：\n");
            for (Map<String, Object> q : pack.qualifications()) {
                sb.append("- [").append(str(q.get("materialTypeLabel"))).append("] ")
                        .append(str(q.get("name")));
                appendIfPresent(sb, "证书编号", q.get("certNo"));
                appendIfPresent(sb, "发证机关", q.get("issuer"));
                appendIfPresent(sb, "等级/范围", q.get("levelOrScope"));
                appendIfPresent(sb, "有效期", validityText(q));
                sb.append("（").append(str(q.get("validityLabel"))).append("）\n");
            }
        }
        if (!pack.invalidQualifications().isEmpty()) {
            sb.append("\n已过期/失效资质（不得作为有效资质或加分项引用）：\n");
            for (Map<String, Object> q : pack.invalidQualifications()) {
                sb.append("- ").append(str(q.get("name"))).append("（").append(str(q.get("reason"))).append("）\n");
            }
        }
        if (!pack.materialChunks().isEmpty()) {
            sb.append("\n企业内部资料片段（当前投标人主体，仅作参考；须以有效资质台账与原件为准）：\n");
            for (Map<String, Object> m : pack.materialChunks()) {
                sb.append("【").append(str(m.get("title")));
                String locator = str(m.get("locator"));
                if (!locator.isBlank()) {
                    sb.append(" · ").append(locator);
                }
                sb.append("】").append(str(m.get("content"))).append('\n');
            }
        }
        if (!pack.kbChunks().isEmpty()) {
            sb.append("\n参考资料（千帆知识库检索片段，仅作参考）：\n");
            for (Map<String, Object> k : pack.kbChunks()) {
                sb.append("【").append(str(k.get("documentName"))).append("】")
                        .append(str(k.get("content"))).append('\n');
            }
        }
        if (rewrite != null) {
            sb.append("\n改写意见：").append(cut(rewrite, 800)).append('\n');
            if (current != null && current.content() != null && !current.content().isBlank()) {
                sb.append("当前章节正文（请在此正文基础上按意见修改，保留未涉及内容）：\n")
                        .append(cut(current.content(), 6000)).append('\n');
            }
            sb.append("\n请输出修改后的完整章节正文。");
        } else {
            sb.append("\n请直接撰写本章节完整正文。");
        }
        return sb.toString();
    }

    private static void appendIfPresent(StringBuilder sb, String label, Object value) {
        String text = str(value).trim();
        if (!text.isEmpty()) {
            sb.append("，").append(label).append("：").append(cut(text, 160));
        }
    }

    private static String validityText(Map<String, Object> q) {
        String from = str(q.get("validFrom")).trim();
        String to = str(q.get("validTo")).trim();
        if (from.isEmpty() && to.isEmpty()) {
            return "";
        }
        return (from.isEmpty() ? "长期" : from) + " 至 " + (to.isEmpty() ? "长期" : to);
    }

    private static String normalizeContent(String raw, String title) {        String text = raw == null ? "" : raw.strip();
        if (text.startsWith("```")) {
            int first = text.indexOf('\n');
            int last = text.lastIndexOf("```");
            if (first >= 0 && last > first) {
                text = text.substring(first + 1, last).strip();
            }
        }
        if (!text.startsWith("#")) {
            text = "## " + title + "\n\n" + text;
        }
        return text;
    }

    private Map<String, Object> coverage(String tenantId, String projectId, String fullText) {
        List<Map<String, Object>> enabled;
        try {
            enabled = clauses.list(tenantId, projectId, null, null, null, true, CLAUSE_LIST_LIMIT, 0);
        } catch (RuntimeException e) {
            enabled = List.of();
        }
        boolean hasText = fullText != null && !fullText.isBlank();
        Set<String> text = hasText ? BidWritingEvidence.bigrams(fullText) : Set.of();
        int covered = 0;
        List<Map<String, Object>> uncovered = new ArrayList<>();
        for (Map<String, Object> clause : enabled) {
            List<String> keywords = new ArrayList<>();
            if (clause.get("keywords") instanceof List<?> list) {
                for (Object o : list) {
                    String k = str(o).trim();
                    if (k.length() >= 2) {
                        keywords.add(k);
                    }
                }
            }
            boolean hit = false;
            if (hasText) {
                if (!keywords.isEmpty()) {
                    for (String keyword : keywords) {
                        if (fullText.contains(keyword)) {
                            hit = true;
                            break;
                        }
                    }
                } else {
                    String title = str(clause.get("title")).replaceAll("\\s+", "");
                    if (title.length() >= 4 && fullText.contains(title.substring(0, Math.min(12, title.length())))) {
                        hit = true;
                    }
                }
            }
            if (hit) {
                covered++;
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("clauseId", clause.get("clauseId"));
            row.put("code", clause.get("code"));
            row.put("title", cut(str(clause.get("title")), 120));
            row.put("body", cut(str(clause.get("body")), 240));
            String category = str(clause.get("category"));
            row.put("category", category);
            row.put("categoryLabel", BidConstants.CATEGORY_LABELS.getOrDefault(category, category));
            row.put("locator", clause.get("locator"));
            uncovered.add(row);
        }
        int total = enabled.size();
        double pct = total == 0 ? 0.0 : Math.round(covered * 1000.0 / total) / 10.0;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", total);
        result.put("covered", covered);
        result.put("pct", pct);
        result.put("uncovered", uncovered);
        return result;
    }

    private Map<String, Object> generateOut(String chapterId, String versionId, int versionNo, int words,
            String modelSummary, List<String> degradedReasons, int clausesUsed, int kbChunks,
            int qualificationsUsed, int materialChunksUsed) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("generated", true);
        out.put("chapterId", chapterId);
        out.put("versionId", versionId);
        out.put("versionNo", versionNo);
        out.put("wordCount", words);
        out.put("modelSummary", modelSummary == null ? "" : modelSummary);
        out.put("degradedReasons", degradedReasons == null ? List.of() : degradedReasons);
        out.put("clausesUsed", clausesUsed);
        out.put("kbChunks", kbChunks);
        out.put("qualificationsUsed", qualificationsUsed);
        out.put("materialChunksUsed", materialChunksUsed);
        return out;
    }

    private Draft requireDraft(String tenantId, String projectId, String subject) {
        String clean = requireSubject(subject);
        return store.findDraft(tenantId, projectId, clean)
                .orElseThrow(() -> BidToolException.badParam("尚未初始化「" + clean + "」的标书草稿：请先初始化目录"));
    }

    private Chapter requireChapter(Draft draft, String chapterId) {
        String id = trim(chapterId);
        if (id == null) {
            throw BidToolException.badParam("必须指定章节（chapterId）");
        }
        return store.findChapter(draft.draftId(), id)
                .orElseThrow(() -> BidToolException.badParam("章节不存在：" + id));
    }

    private static String requireSubject(String subject) {
        String clean = trim(subject);
        if (clean == null) {
            throw BidToolException.badParam("必须指定投标人（subject）");
        }
        return clean;
    }

    public static String factStatusLabel(String status) {
        return switch (status == null ? "" : status) {
            case "confirmed" -> "已确认";
            case "ignored" -> "已忽略";
            default -> "待确认";
        };
    }

    public static String changeLabel(String source) {
        return switch (source == null ? "" : source) {
            case "generated" -> "模型生成";
            case "rewrite" -> "按意见改写";
            case "manual_edit" -> "人工编辑";
            case "restore" -> "版本还原";
            case "template" -> "模板原文";
            default -> source == null ? "" : source;
        };
    }

    private static String outlineSourceLabel(String source) {
        return switch (source == null ? "" : source) {
            case "tender_format" -> "招标文件格式优先";
            case "user_confirmed" -> "人工确认目录";
            case "fallback" -> "通用建议目录（待确认）";
            default -> source == null ? "" : source;
        };
    }

    private static Map<String, Object> issueMap(Issue issue) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("issueId", issue.issueId());
        row.put("chapterId", issue.chapterId());
        row.put("issueType", issue.issueType());
        row.put("typeLabel", switch (issue.issueType() == null ? "" : issue.issueType()) {
            case "fact_missing" -> "事实缺失";
            case "term" -> "口吻/禁用词";
            case "placeholder" -> "占位未填";
            case "word_count" -> "字数不足";
            case "chapter_missing" -> "章节未生成";
            case "uncovered_clause" -> "要求未覆盖";
            default -> issue.issueType();
        });
        row.put("severity", issue.severity());
        row.put("severityLabel", switch (issue.severity() == null ? "" : issue.severity()) {
            case "HIGH" -> "高";
            case "MEDIUM" -> "中";
            case "LOW" -> "低";
            default -> issue.severity();
        });
        row.put("issueText", issue.issueText());
        row.put("evidence", issue.evidence() == null ? "" : issue.evidence());
        row.put("status", issue.status());
        row.put("createdAt", issue.createdAt());
        return row;
    }

    private static Map<String, Object> emptyView(Map<String, Object> out) {
        out.put("hasDraft", false);
        out.put("facts", List.of());
        out.put("chapters", List.of());
        out.put("issues", List.of());
        out.put("uncoveredClauses", List.of());
        Map<String, Object> coverage = new LinkedHashMap<>();
        coverage.put("total", 0);
        coverage.put("covered", 0);
        coverage.put("pct", 0.0);
        out.put("coverage", coverage);
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("chaptersTotal", 0);
        summary.put("generated", 0);
        summary.put("planned", 0);
        summary.put("wordsTotal", 0);
        summary.put("factsTotal", 0);
        summary.put("factsConfirmed", 0);
        summary.put("factsPending", 0);
        summary.put("issuesTotal", 0);
        summary.put("coveragePct", 0.0);
        summary.put("coverageCovered", 0);
        summary.put("coverageTotal", 0);
        out.put("summary", summary);
        return out;
    }

    /** 中文字符/词估算：去掉空白与 Markdown 标记后按码点计数。 */
    public static int countWords(String text) {
        if (text == null) {
            return 0;
        }
        String clean = text.replaceAll("[#*`>|\\-\\s]", "");
        return clean.codePointCount(0, clean.length());
    }

    private String jsonText(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (Exception e) {
            return "{}";
        }
    }

    private static String snippet(String content, String needle) {
        int idx = content.indexOf(needle);
        if (idx < 0) {
            return "";
        }
        int start = Math.max(0, idx - 18);
        int end = Math.min(content.length(), idx + needle.length() + 18);
        return content.substring(start, end).replace('\n', ' ');
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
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

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> castList(Object value) {
        if (!(value instanceof List<?> list)) {
            return new ArrayList<>();
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof Map<?, ?> m) {
                out.add((Map<String, Object>) m);
            }
        }
        return out;
    }
}
