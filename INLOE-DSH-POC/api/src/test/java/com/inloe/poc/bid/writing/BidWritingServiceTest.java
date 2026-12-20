package com.inloe.poc.bid.writing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.inloe.poc.bid.BidBlockStore;
import com.inloe.poc.bid.BidClauseStore;
import com.inloe.poc.bid.BidDocumentRepository;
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
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class BidWritingServiceTest {

    private static final String TENANT = "tenant_001";
    private static final String PROJECT = "project_001";
    private static final String SUBJECT = "北京示例科技有限公司";
    private static final String DRAFT_ID = "wdr_1";

    @Mock
    private BidDocumentRepository documents;
    @Mock
    private BidProjectRepository projects;
    @Mock
    private BidBlockStore blocks;
    @Mock
    private BidClauseStore clauses;
    @Mock
    private BidWritingStore store;
    @Mock
    private BidWritingModel model;
    @Mock
    private BidWritingEvidence evidence;

    private BidWritingService service;

    @BeforeEach
    void setUp() {
        BidWritingProperties props = new BidWritingProperties(true, 60, 1024, 10, 5, 2, 50, 100, true);
        service = new BidWritingService(documents, projects, blocks, clauses, store, model, evidence,
                props, new ObjectMapper());
    }

    @Test
    void prepareCreatesFallbackOutlineAndPendingFacts() {
        BidProject project = new BidProject(PROJECT, TENANT, "金隅试点项目", "BBMG-001", "金隅集团",
                "BIDDER", LocalDateTime.of(2026, 12, 31, 9, 0), "tender", null,
                LocalDateTime.of(2026, 12, 7, 9, 0), "org_1");
        when(projects.find(TENANT, PROJECT)).thenReturn(Optional.of(project));
        when(store.findDraft(TENANT, PROJECT, SUBJECT)).thenReturn(Optional.empty());
        when(documents.list(TENANT, PROJECT, null, null, 200)).thenReturn(List.of());
        Draft draft = draft("fallback");
        when(store.createDraft(eq(TENANT), eq(PROJECT), eq(SUBJECT), eq("金隅试点项目 投标文件"),
                eq("fallback"), anyString(), eq("user_001"), eq("测试用户"))).thenReturn(draft);
        when(store.insertChapters(eq(TENANT), eq(PROJECT), eq(DRAFT_ID), anyList())).thenReturn(5);
        when(store.listChapters(DRAFT_ID)).thenReturn(List.of(
                chapter("wch_1", "投标函及投标承诺", "locked_outline", 1, "planned", null),
                chapter("wch_2", "资格审查资料", "locked_outline", 2, "planned", null),
                chapter("wch_3", "商务响应与报价说明", "locked_outline", 3, "planned", null),
                chapter("wch_4", "技术方案与服务实施", "locked_outline", 4, "planned", null),
                chapter("wch_5", "服务保障与交付承诺", "locked_outline", 5, "planned", null)));
        when(store.listFacts(DRAFT_ID)).thenReturn(List.of(
                new Fact("wft_1", DRAFT_ID, "project_name", "项目名称", "金隅试点项目", "pending", "项目登记"),
                new Fact("wft_2", DRAFT_ID, "project_code", "项目编号", "BBMG-001", "pending", "项目登记"),
                new Fact("wft_3", DRAFT_ID, "buyer_name", "采购人/招标人", "金隅集团", "pending", "项目登记"),
                new Fact("wft_4", DRAFT_ID, "bidder_name", "投标人名称", SUBJECT, "pending", "投标文件投标人"),
                new Fact("wft_5", DRAFT_ID, "project_deadline", "投标截止时间", "2026-12-31 09:00",
                        "pending", "项目登记")));

        Map<String, Object> result = service.prepare(TENANT, PROJECT, SUBJECT, "user_001", "测试用户");

        assertEquals(true, result.get("created"));
        assertEquals(DRAFT_ID, result.get("draftId"));
        assertEquals(5, result.get("chapters"));
        assertEquals(5, result.get("facts"));
        assertTrue(String.valueOf(result.get("outlineNotes")).contains("通用投标文件结构"));
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<ChapterDraft>> captor = ArgumentCaptor.forClass(List.class);
        verify(store).insertChapters(eq(TENANT), eq(PROJECT), eq(DRAFT_ID), captor.capture());
        List<ChapterDraft> inserted = captor.getValue();
        assertEquals(5, inserted.size());
        assertEquals("投标函及投标承诺", inserted.get(0).title());
        assertTrue(inserted.stream().allMatch(c -> "locked_outline".equals(c.chapterType()) && c.needsReview()));
        verify(store, times(5)).insertFactIfAbsent(eq(TENANT), eq(PROJECT), eq(DRAFT_ID), anyString(),
                anyString(), anyString(), anyString());
        verify(store).insertFactIfAbsent(TENANT, PROJECT, DRAFT_ID, "bidder_name", "投标人名称", SUBJECT,
                "投标文件投标人");
    }

    @Test
    void prepareReusesExistingDraft() {
        when(projects.find(TENANT, PROJECT)).thenReturn(Optional.of(new BidProject(PROJECT, TENANT,
                "金隅试点项目", "BBMG-001", "金隅集团", "BIDDER", null, "tender", null,
                LocalDateTime.of(2026, 12, 7, 9, 0), "org_1")));
        when(store.findDraft(TENANT, PROJECT, SUBJECT)).thenReturn(Optional.of(draft("tender_format")));
        when(store.listChapters(DRAFT_ID)).thenReturn(List.of(
                chapter("wch_1", "技术部分", "locked_outline", 1, "planned", null)));

        Map<String, Object> result = service.prepare(TENANT, PROJECT, SUBJECT, "user_001", "测试用户");

        assertEquals(false, result.get("created"));
        assertEquals(DRAFT_ID, result.get("draftId"));
        verify(store, never()).createDraft(any(), any(), any(), any(), any(), any(), any(), any());
        verify(store, never()).insertFactIfAbsent(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void generateBlockedWhenFactsPending() {
        when(store.findDraft(TENANT, PROJECT, SUBJECT)).thenReturn(Optional.of(draft("tender_format")));
        when(store.findChapter(DRAFT_ID, "wch_1"))
                .thenReturn(Optional.of(chapter("wch_1", "技术方案", "locked_outline", 1, "planned", null)));
        when(store.listFacts(DRAFT_ID)).thenReturn(List.of(
                new Fact("wft_1", DRAFT_ID, "project_name", "项目名称", "金隅试点项目", "pending", "项目登记")));

        BidToolException error = assertThrows(BidToolException.class,
                () -> service.generateChapter(TENANT, PROJECT, SUBJECT, "wch_1", null, "user_001"));

        assertTrue(error.getMessage().contains("未确认事实"));
        verifyNoInteractions(model);
        verify(store, never()).insertVersion(any(), any(), any(), any(), anyInt(), any(), anyInt(), any(),
                any(), any(), any(), any());
    }

    @Test
    void generateTemplateChapterCopiesTenderTextWithoutModel() {
        String template = "投标函\n致：招标人\n我方投标总价：人民币____元（大写）____\n签字盖章";
        Chapter chapter = new Chapter("wch_1", DRAFT_ID, "投标函", "locked_template", 1, "planned", 0,
                "按招标原文复制", template, "第二章 格式", null, false);
        when(store.findDraft(TENANT, PROJECT, SUBJECT)).thenReturn(Optional.of(draft("tender_format")));
        when(store.findChapter(DRAFT_ID, "wch_1")).thenReturn(Optional.of(chapter));
        when(store.listFacts(DRAFT_ID)).thenReturn(List.of(
                new Fact("wft_1", DRAFT_ID, "project_name", "项目名称", "金隅试点项目", "ignored", "项目登记")));
        when(store.nextVersionNo("wch_1")).thenReturn(1);
        Version saved = new Version("wvr_1", "wch_1", 1, "## 投标函", 100, "{}", "template",
                "按招标文件原文复制模板章", null, "user_001", "2026-12-19 10:00:00");
        when(store.insertVersion(eq(TENANT), eq(PROJECT), eq(DRAFT_ID), eq("wch_1"), eq(1), anyString(),
                anyInt(), anyString(), eq("template"), anyString(), isNull(), eq("user_001")))
                .thenReturn(saved);

        Map<String, Object> result = service.generateChapter(TENANT, PROJECT, SUBJECT, "wch_1", null,
                "user_001");

        assertEquals("wvr_1", result.get("versionId"));
        assertEquals(1, result.get("versionNo"));
        verifyNoInteractions(model);
        verifyNoInteractions(evidence);
        ArgumentCaptor<String> content = ArgumentCaptor.forClass(String.class);
        verify(store).insertVersion(eq(TENANT), eq(PROJECT), eq(DRAFT_ID), eq("wch_1"), eq(1),
                content.capture(), anyInt(), anyString(), eq("template"), anyString(), isNull(),
                eq("user_001"));
        assertEquals("## 投标函\n\n" + template, content.getValue());
        verify(store).updateChapterCurrent(TENANT, PROJECT, "wch_1", "wvr_1", "generated");
    }

    @Test
    void generateTemplateChapterRejectsMissingTemplate() {
        when(store.findDraft(TENANT, PROJECT, SUBJECT)).thenReturn(Optional.of(draft("tender_format")));
        when(store.findChapter(DRAFT_ID, "wch_1"))
                .thenReturn(Optional.of(chapter("wch_1", "投标函", "locked_template", 1, "planned", null)));
        when(store.listFacts(DRAFT_ID)).thenReturn(List.of());

        BidToolException error = assertThrows(BidToolException.class,
                () -> service.generateChapter(TENANT, PROJECT, SUBJECT, "wch_1", null, "user_001"));

        assertTrue(error.getMessage().contains("缺少招标文件原始模板正文"));
        verifyNoInteractions(model);
    }

    @Test
    void generateOutlineChapterCallsModelWithEvidenceAndNormalizes() {
        Chapter chapter = chapter("wch_1", "技术方案", "locked_outline", 1, "planned", null);
        when(store.findDraft(TENANT, PROJECT, SUBJECT)).thenReturn(Optional.of(draft("tender_format")));
        when(store.findChapter(DRAFT_ID, "wch_1")).thenReturn(Optional.of(chapter));
        when(store.listFacts(DRAFT_ID)).thenReturn(List.of(
                new Fact("wft_1", DRAFT_ID, "project_name", "项目名称", "金隅试点项目", "confirmed", "项目登记"),
                new Fact("wft_2", DRAFT_ID, "bidder_name", "投标人名称", SUBJECT, "confirmed", "投标文件投标人")));
        when(store.findVersion("wch_1", null)).thenReturn(Optional.empty());
        BidWritingEvidence.Pack pack = new BidWritingEvidence.Pack(
                List.of(Map.of("code", "1.1", "categoryLabel", "技术响应", "title", "实施方案",
                        "body", "须提供实施方案", "locator", "第三章")),
                List.of(Map.of("documentName", "公司简介.docx", "content", "本公司拥有专业团队", "score", 0.9)),
                List.of(Map.of("checkCode", "A05", "severity", "HIGH", "suggestion", "补充人员证书")),
                List.of("未配置千帆知识库 OpenAPI（仅使用条款底账与项目事实）"));
        when(evidence.collect(TENANT, PROJECT, DRAFT_ID, SUBJECT, "技术方案", "按招标要求扩写"))
                .thenReturn(pack);
        when(model.complete(eq(TENANT), anyString(), anyString())).thenReturn(new BidWritingModel.Result(
                "```markdown\n## 技术方案\n\n本公司承诺按招标要求提供实施方案。\n```", "baidu", "qwen38-27b"));
        when(store.nextVersionNo("wch_1")).thenReturn(2);
        Version saved = new Version("wvr_2", "wch_1", 2, "## 技术方案", 20, "{}", "generated",
                "模型生成", "baidu/qwen38-27b", "user_001", "2026-12-19 10:00:00");
        when(store.insertVersion(eq(TENANT), eq(PROJECT), eq(DRAFT_ID), eq("wch_1"), eq(2), anyString(),
                anyInt(), anyString(), eq("generated"), anyString(), eq("baidu/qwen38-27b"),
                eq("user_001"))).thenReturn(saved);

        Map<String, Object> result = service.generateChapter(TENANT, PROJECT, SUBJECT, "wch_1", null,
                "user_001");

        assertEquals("wvr_2", result.get("versionId"));
        assertEquals(2, result.get("versionNo"));
        assertEquals("baidu/qwen38-27b", result.get("modelSummary"));
        assertEquals(1, result.get("clausesUsed"));
        assertEquals(1, result.get("kbChunks"));
        ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
        verify(model).complete(eq(TENANT), anyString(), prompt.capture());
        String userPrompt = prompt.getValue();
        assertTrue(userPrompt.contains("项目名称：金隅试点项目"));
        assertTrue(userPrompt.contains("招标要求条款"));
        assertTrue(userPrompt.contains("须提供实施方案"));
        assertTrue(userPrompt.contains("补充人员证书"));
        assertTrue(userPrompt.contains("公司简介.docx"));
        ArgumentCaptor<String> content = ArgumentCaptor.forClass(String.class);
        verify(store).insertVersion(eq(TENANT), eq(PROJECT), eq(DRAFT_ID), eq("wch_1"), eq(2),
                content.capture(), anyInt(), anyString(), eq("generated"), anyString(),
                eq("baidu/qwen38-27b"), eq("user_001"));
        assertFalse(content.getValue().startsWith("```"));
        assertTrue(content.getValue().startsWith("## 技术方案"));
        verify(store).updateChapterCurrent(TENANT, PROJECT, "wch_1", "wvr_2", "generated");
    }

    @Test
    void generateOutlineChapterInjectsQualificationAndMaterialEvidence() {
        Chapter chapter = chapter("wch_1", "技术方案", "locked_outline", 1, "planned", null);
        when(store.findDraft(TENANT, PROJECT, SUBJECT)).thenReturn(Optional.of(draft("tender_format")));
        when(store.findChapter(DRAFT_ID, "wch_1")).thenReturn(Optional.of(chapter));
        when(store.listFacts(DRAFT_ID)).thenReturn(List.of(
                new Fact("wft_1", DRAFT_ID, "bidder_name", "投标人名称", SUBJECT, "confirmed", "投标文件投标人")));
        when(store.findVersion("wch_1", null)).thenReturn(Optional.empty());
        BidWritingEvidence.Pack pack = new BidWritingEvidence.Pack(
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(Map.of("materialTypeLabel", "资质证书", "name", "建筑业企业资质",
                        "certNo", "D123", "issuer", "住建委", "levelOrScope", "一级",
                        "validFrom", "2026-01-01", "validTo", "2027-12-31", "validityLabel", "有效")),
                List.of(Map.of("title", "管理体系认证证书", "locator", "第 1 页",
                        "content", "已通过 ISO9001 质量管理体系认证")),
                List.of(Map.of("name", "已过期证书", "reason", "已过有效期")),
                List.of());
        when(evidence.collect(TENANT, PROJECT, DRAFT_ID, SUBJECT, "技术方案", "按招标要求扩写"))
                .thenReturn(pack);
        when(model.complete(eq(TENANT), anyString(), anyString())).thenReturn(new BidWritingModel.Result(
                "## 技术方案\n\n本公司具备建筑业企业资质（证书编号 D123）。", "baidu", "qwen38-27b"));
        when(store.nextVersionNo("wch_1")).thenReturn(2);
        when(store.insertVersion(eq(TENANT), eq(PROJECT), eq(DRAFT_ID), eq("wch_1"), eq(2), anyString(),
                anyInt(), anyString(), eq("generated"), anyString(), eq("baidu/qwen38-27b"),
                eq("user_001"))).thenReturn(new Version("wvr_2", "wch_1", 2, "## 技术方案", 20, "{}",
                        "generated", "模型生成", "baidu/qwen38-27b", "user_001", "2026-12-19 10:00:00"));

        Map<String, Object> result = service.generateChapter(TENANT, PROJECT, SUBJECT, "wch_1", null,
                "user_001");

        assertEquals(1, result.get("qualificationsUsed"));
        assertEquals(1, result.get("materialChunksUsed"));
        ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
        verify(model).complete(eq(TENANT), anyString(), prompt.capture());
        String userPrompt = prompt.getValue();
        assertTrue(userPrompt.contains("企业有效资质与资信台账"));
        assertTrue(userPrompt.contains("建筑业企业资质"));
        assertTrue(userPrompt.contains("证书编号：D123"));
        assertTrue(userPrompt.contains("发证机关：住建委"));
        assertTrue(userPrompt.contains("有效期：2026-01-01 至 2027-12-31"));
        assertTrue(userPrompt.contains("已过期/失效资质（不得作为有效资质或加分项引用）"));
        assertTrue(userPrompt.contains("已过期证书（已过有效期）"));
        assertTrue(userPrompt.contains("企业内部资料片段"));
        assertTrue(userPrompt.contains("已通过 ISO9001 质量管理体系认证"));
    }

    @Test
    void rewriteChapterPassesInstructionAndCurrentContent() {
        Chapter chapter = new Chapter("wch_1", DRAFT_ID, "技术方案", "locked_outline", 1, "generated", 100,
                "按招标要求扩写", "", "", "wvr_1", false);
        when(store.findDraft(TENANT, PROJECT, SUBJECT)).thenReturn(Optional.of(draft("tender_format")));
        when(store.findChapter(DRAFT_ID, "wch_1")).thenReturn(Optional.of(chapter));
        when(store.listFacts(DRAFT_ID)).thenReturn(List.of());
        when(store.findVersion("wch_1", "wvr_1")).thenReturn(Optional.of(new Version("wvr_1", "wch_1", 1,
                "## 技术方案\n\n旧正文内容", 10, "{}", "generated", "模型生成", null, "user_001",
                "2026-12-19 09:00:00")));
        when(evidence.collect(eq(TENANT), eq(PROJECT), eq(DRAFT_ID), eq(SUBJECT), eq("技术方案"), any()))
                .thenReturn(new BidWritingEvidence.Pack(List.of(), List.of(), List.of(), List.of()));
        when(model.complete(eq(TENANT), anyString(), anyString())).thenReturn(new BidWritingModel.Result(
                "## 技术方案\n\n新正文内容", "baidu", "qwen38-27b"));
        when(store.nextVersionNo("wch_1")).thenReturn(2);
        when(store.insertVersion(eq(TENANT), eq(PROJECT), eq(DRAFT_ID), eq("wch_1"), eq(2), anyString(),
                anyInt(), anyString(), eq("rewrite"), anyString(), eq("baidu/qwen38-27b"),
                eq("user_001"))).thenReturn(new Version("wvr_2", "wch_1", 2, "## 技术方案", 10, "{}",
                        "rewrite", "突出本地服务团队", "baidu/qwen38-27b", "user_001", "2026-12-19 10:00:00"));

        Map<String, Object> result = service.generateChapter(TENANT, PROJECT, SUBJECT, "wch_1",
                "突出本地服务团队", "user_001");

        assertEquals(2, result.get("versionNo"));
        ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
        verify(model).complete(eq(TENANT), anyString(), prompt.capture());
        assertTrue(prompt.getValue().contains("改写意见：突出本地服务团队"));
        assertTrue(prompt.getValue().contains("旧正文内容"));
        ArgumentCaptor<String> instruction = ArgumentCaptor.forClass(String.class);
        verify(store).insertVersion(eq(TENANT), eq(PROJECT), eq(DRAFT_ID), eq("wch_1"), eq(2), anyString(),
                anyInt(), anyString(), eq("rewrite"), instruction.capture(), eq("baidu/qwen38-27b"),
                eq("user_001"));
        assertEquals("突出本地服务团队", instruction.getValue());
    }

    @Test
    void saveManualAndRestoreAppendNewVersions() {
        when(store.findDraft(TENANT, PROJECT, SUBJECT)).thenReturn(Optional.of(draft("tender_format")));
        when(store.findChapter(DRAFT_ID, "wch_1"))
                .thenReturn(Optional.of(chapter("wch_1", "技术方案", "locked_outline", 1, "planned", null)));
        when(store.nextVersionNo("wch_1")).thenReturn(1, 2);
        Version manual = new Version("wvr_1", "wch_1", 1, "## 人工正文", 6, "{}", "manual_edit",
                "人工编辑", null, "user_001", "2026-12-19 10:00:00");
        when(store.insertVersion(eq(TENANT), eq(PROJECT), eq(DRAFT_ID), eq("wch_1"), eq(1), anyString(),
                anyInt(), anyString(), eq("manual_edit"), anyString(), isNull(), eq("user_001")))
                .thenReturn(manual);
        when(store.findVersion("wch_1", "wvr_1")).thenReturn(Optional.of(manual));
        Version restored = new Version("wvr_2", "wch_1", 2, "## 人工正文", 6, "{}", "restore",
                "还原至 v1", null, "user_001", "2026-12-19 10:05:00");
        when(store.insertVersion(eq(TENANT), eq(PROJECT), eq(DRAFT_ID), eq("wch_1"), eq(2), anyString(),
                anyInt(), anyString(), eq("restore"), eq("还原至 v1"), isNull(), eq("user_001")))
                .thenReturn(restored);

        Map<String, Object> saved = service.saveManual(TENANT, PROJECT, SUBJECT, "wch_1", "## 人工正文",
                "user_001");
        assertEquals("wvr_1", saved.get("versionId"));
        assertEquals(1, saved.get("versionNo"));

        Map<String, Object> back = service.restoreVersion(TENANT, PROJECT, SUBJECT, "wch_1", "wvr_1",
                "user_001");
        assertEquals("wvr_2", back.get("versionId"));
        assertEquals(2, back.get("versionNo"));
        verify(store, times(2)).updateChapterCurrent(eq(TENANT), eq(PROJECT), eq("wch_1"), anyString(),
                eq("generated"));

        BidToolException blank = assertThrows(BidToolException.class,
                () -> service.saveManual(TENANT, PROJECT, SUBJECT, "wch_1", "   ", "user_001"));
        assertTrue(blank.getMessage().contains("不能为空"));
    }

    @Test
    void checkConsistencyProducesFactTermPlaceholderWordCountMissingAndCoverageIssues() {
        Chapter generated = new Chapter("wch_1", DRAFT_ID, "技术方案", "locked_outline", 1, "generated", 100,
                "扩写", "", "", "wvr_1", false);
        Chapter missing = chapter("wch_2", "商务响应", "locked_outline", 2, "planned", null);
        when(store.findDraft(TENANT, PROJECT, SUBJECT)).thenReturn(Optional.of(draft("tender_format")));
        when(store.listFacts(DRAFT_ID)).thenReturn(List.of(
                new Fact("wft_1", DRAFT_ID, "project_name", "项目名称", "金隅试点项目", "confirmed", "项目登记")));
        when(store.listChapters(DRAFT_ID)).thenReturn(List.of(generated, missing));
        when(store.findVersion("wch_1", "wvr_1")).thenReturn(Optional.of(new Version("wvr_1", "wch_1", 1,
                "## 技术方案\n\n我们承诺，待补充。", 12, "{}", "generated", "模型生成", null,
                "user_001", "2026-12-19 09:00:00")));
        when(store.findVersion(eq("wch_2"), isNull())).thenReturn(Optional.empty());
        Map<String, Object> clause = new LinkedHashMap<>();
        clause.put("clauseId", "clc_1");
        clause.put("code", "1.1");
        clause.put("title", "营业执照");
        clause.put("body", "须提供营业执照");
        clause.put("keywords", List.of("营业执照"));
        clause.put("category", "qualification");
        clause.put("locator", "第一章");
        when(clauses.list(TENANT, PROJECT, null, null, null, true, 500, 0)).thenReturn(List.of(clause));
        AtomicReference<List<IssueDraft>> captured = new AtomicReference<>(List.of());
        when(store.replaceIssues(eq(TENANT), eq(PROJECT), eq(DRAFT_ID), anyList())).thenAnswer(inv -> {
            @SuppressWarnings("unchecked")
            List<IssueDraft> issues = inv.getArgument(3);
            captured.set(new ArrayList<>(issues));
            return issues.size();
        });
        when(store.listIssues(DRAFT_ID)).thenAnswer(inv -> {
            List<Issue> rows = new ArrayList<>();
            int i = 0;
            for (IssueDraft d : captured.get()) {
                rows.add(new Issue("wis_" + (++i), d.chapterId(), d.issueType(), d.severity(), d.issueText(),
                        d.evidence(), "open", "2026-12-19 10:00:00"));
            }
            return rows;
        });

        Map<String, Object> result = service.checkConsistency(TENANT, PROJECT, SUBJECT);

        List<IssueDraft> issues = captured.get();
        Map<String, IssueDraft> byType = new LinkedHashMap<>();
        for (IssueDraft issue : issues) {
            byType.put(issue.issueType(), issue);
        }
        assertEquals("HIGH", byType.get("fact_missing").severity());
        assertTrue(byType.get("fact_missing").issueText().contains("项目名称"));
        assertEquals("HIGH", byType.get("chapter_missing").severity());
        assertTrue(byType.get("chapter_missing").issueText().contains("商务响应"));
        assertEquals("MEDIUM", byType.get("term").severity());
        assertEquals("MEDIUM", byType.get("placeholder").severity());
        assertEquals("LOW", byType.get("word_count").severity());
        assertEquals("LOW", byType.get("uncovered_clause").severity());
        assertTrue(byType.get("term").issueText().contains("我们"));
        assertTrue(byType.get("placeholder").issueText().contains("待补充"));
        assertEquals(issues.size(), result.get("issuesTotal"));
        Map<?, ?> coverage = (Map<?, ?>) result.get("coverage");
        assertEquals(1, coverage.get("total"));
        assertEquals(0, coverage.get("covered"));
        assertEquals(0.0, coverage.get("pct"));
        @SuppressWarnings("unchecked")
        Map<String, Integer> bySeverity = (Map<String, Integer>) result.get("bySeverity");
        assertEquals(2, bySeverity.get("HIGH"));
        assertEquals(2, bySeverity.get("MEDIUM"));
        assertEquals(2, bySeverity.get("LOW"));
    }

    @Test
    void checkConsistencyRequiresAtLeastOneGeneratedChapter() {
        when(store.findDraft(TENANT, PROJECT, SUBJECT)).thenReturn(Optional.of(draft("tender_format")));
        when(store.listFacts(DRAFT_ID)).thenReturn(List.of());
        when(store.listChapters(DRAFT_ID)).thenReturn(List.of(
                chapter("wch_1", "技术方案", "locked_outline", 1, "planned", null)));
        when(store.findVersion(eq("wch_1"), isNull())).thenReturn(Optional.empty());

        BidToolException error = assertThrows(BidToolException.class,
                () -> service.checkConsistency(TENANT, PROJECT, SUBJECT));
        assertTrue(error.getMessage().contains("尚未生成任何章节正文"));
    }

    private static Draft draft(String source) {
        return new Draft(DRAFT_ID, TENANT, PROJECT, SUBJECT, "金隅试点项目 投标文件", "draft", source,
                "来源：招标文件格式章节", "测试用户", "2026-12-19 09:00:00");
    }

    private static Chapter chapter(String id, String title, String type, int sort, String status,
            String currentVersionId) {
        return new Chapter(id, DRAFT_ID, title, type, sort, status, 100,
                "locked_template".equals(type) ? "按招标原文复制" : "按招标要求扩写", "", "第二章", currentVersionId,
                false);
    }
}
