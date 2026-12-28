package com.inloe.poc.bid.writing;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * 标书撰写存取：草稿、事实确认、章节、章节版本与一致性检查问题。
 * 所有查询按 tenant_id + project_id + draft_id 收口，版本只追加不覆盖。
 */
@Repository
public class BidWritingStore {

    private final JdbcTemplate jdbc;

    public BidWritingStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record Draft(String draftId, String tenantId, String projectId, String subject, String title,
            String status, String outlineSource, String outlineNotes, String createdByName, String createdAt) {
    }

    public record Fact(String factId, String draftId, String factKey, String factLabel, String factValue,
            String status, String source) {
    }

    public record Chapter(String chapterId, String draftId, String title, String chapterType, int sortOrder,
            String status, int targetWords, String brief, String templateSource, String templateLocator,
            String currentVersionId, boolean needsReview) {
    }

    public record ChapterDraft(String title, String chapterType, int sortOrder, int targetWords, String brief,
            String templateSource, String templateLocator, boolean needsReview) {
    }

    public record Version(String versionId, String chapterId, int versionNo, String content, int wordCount,
            String evidenceJson, String changeSource, String instruction, String modelSummary,
            String createdBy, String createdAt) {
    }

    public record IssueDraft(String chapterId, String issueType, String severity, String issueText,
            String evidence) {
    }

    public record Issue(String issueId, String chapterId, String issueType, String severity, String issueText,
            String evidence, String status, String createdAt) {
    }

    public Optional<Draft> findDraft(String tenantId, String projectId, String subject) {
        return jdbc.query("SELECT * FROM bid_writing_draft WHERE tenant_id = ? AND project_id = ? AND subject = ?",
                BidWritingStore::mapDraft, tenantId, projectId, subject).stream().findFirst();
    }

    public Optional<Draft> findDraftById(String tenantId, String projectId, String draftId) {
        return jdbc.query("SELECT * FROM bid_writing_draft WHERE tenant_id = ? AND project_id = ? AND draft_id = ?",
                BidWritingStore::mapDraft, tenantId, projectId, draftId).stream().findFirst();
    }

    public List<Draft> listDrafts(String tenantId, String projectId, int limit) {
        return jdbc.query("SELECT * FROM bid_writing_draft WHERE tenant_id = ? AND project_id = ?"
                + " ORDER BY updated_at DESC LIMIT ?", BidWritingStore::mapDraft, tenantId, projectId, limit);
    }

    public Draft createDraft(String tenantId, String projectId, String subject, String title,
            String outlineSource, String outlineNotes, String createdBy, String createdByName) {
        String draftId = newId("wdr_");
        jdbc.update("""
                INSERT INTO bid_writing_draft
                  (draft_id, tenant_id, project_id, subject, title, status, outline_source, outline_notes,
                   created_by, created_by_name)
                VALUES (?, ?, ?, ?, ?, 'draft', ?, ?, ?, ?)
                """, draftId, tenantId, projectId, subject, title, outlineSource, outlineNotes,
                createdBy, createdByName);
        return findDraftById(tenantId, projectId, draftId)
                .orElseThrow(() -> new IllegalStateException("标书草稿写入后读取失败：" + draftId));
    }

    public void updateDraftOutline(String draftId, String outlineSource, String outlineNotes) {
        jdbc.update("UPDATE bid_writing_draft SET outline_source = ?, outline_notes = ? WHERE draft_id = ?",
                outlineSource, outlineNotes, draftId);
    }

    public void touchDraft(String tenantId, String projectId, String draftId) {
        jdbc.update("UPDATE bid_writing_draft SET updated_at = CURRENT_TIMESTAMP(3)"
                + " WHERE tenant_id = ? AND project_id = ? AND draft_id = ?", tenantId, projectId, draftId);
    }

    public List<Fact> listFacts(String draftId) {
        return jdbc.query("SELECT * FROM bid_writing_fact WHERE draft_id = ? ORDER BY fact_key",
                BidWritingStore::mapFact, draftId);
    }

    public Optional<Fact> findFact(String draftId, String factKey) {
        return jdbc.query("SELECT * FROM bid_writing_fact WHERE draft_id = ? AND fact_key = ?",
                BidWritingStore::mapFact, draftId, factKey).stream().findFirst();
    }

    /** 初始化内置事实：已存在时刷新名称/来源；未确认项同步最新值，保留人工确认或忽略后的结论。 */
    public void insertFactIfAbsent(String tenantId, String projectId, String draftId, String factKey,
            String factLabel, String factValue, String source) {
        jdbc.update("""
                INSERT INTO bid_writing_fact
                  (fact_id, draft_id, tenant_id, project_id, fact_key, fact_label, fact_value, status, source)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'pending', ?)
                ON DUPLICATE KEY UPDATE
                  fact_label = VALUES(fact_label),
                  fact_value = IF(status = 'pending', VALUES(fact_value), fact_value),
                  source = IF(status = 'pending', VALUES(source), source)
                """, newId("wft_"), draftId, tenantId, projectId, factKey, factLabel, factValue, source);
    }

    public void saveFact(String tenantId, String projectId, String draftId, String factKey, String factLabel,
            String factValue, String status, String source, String updatedBy) {
        jdbc.update("""
                INSERT INTO bid_writing_fact
                  (fact_id, draft_id, tenant_id, project_id, fact_key, fact_label, fact_value, status, source, updated_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE
                  fact_label = COALESCE(VALUES(fact_label), fact_label),
                  fact_value = VALUES(fact_value),
                  status = VALUES(status),
                  source = COALESCE(VALUES(source), source),
                  updated_by = VALUES(updated_by)
                """, newId("wft_"), draftId, tenantId, projectId, factKey, factLabel, factValue, status,
                source, updatedBy);
    }

    public List<Chapter> listChapters(String draftId) {
        return jdbc.query("SELECT * FROM bid_writing_chapter WHERE draft_id = ? ORDER BY sort_order, chapter_no",
                BidWritingStore::mapChapter, draftId);
    }

    public Optional<Chapter> findChapter(String draftId, String chapterId) {
        return jdbc.query("SELECT * FROM bid_writing_chapter WHERE draft_id = ? AND chapter_id = ?",
                BidWritingStore::mapChapter, draftId, chapterId).stream().findFirst();
    }

    @Transactional
    public int insertChapters(String tenantId, String projectId, String draftId, List<ChapterDraft> chapters) {
        if (chapters == null || chapters.isEmpty()) {
            return 0;
        }
        List<Object[]> batch = new ArrayList<>(chapters.size());
        int sort = 1;
        for (ChapterDraft c : chapters) {
            batch.add(new Object[] {
                    newId("wch_"), draftId, tenantId, projectId, sort, c.title(), c.chapterType(),
                    sort, Math.max(0, c.targetWords()), c.brief(), c.templateSource(), c.templateLocator(),
                    c.needsReview() ? 1 : 0
            });
            sort++;
        }
        jdbc.batchUpdate("""
                INSERT INTO bid_writing_chapter
                  (chapter_id, draft_id, tenant_id, project_id, chapter_no, title, chapter_type, sort_order,
                   status, target_words, brief, template_source, template_locator, needs_review)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'planned', ?, ?, ?, ?, ?)
                """, batch);
        return batch.size();
    }

    public void updateChapterCurrent(String tenantId, String projectId, String chapterId,
            String versionId, String status) {
        jdbc.update("""
                UPDATE bid_writing_chapter
                SET current_version_id = ?, status = ?, updated_at = CURRENT_TIMESTAMP(3)
                WHERE tenant_id = ? AND project_id = ? AND chapter_id = ?
                """, versionId, status, tenantId, projectId, chapterId);
    }

    public int nextVersionNo(String chapterId) {
        Integer max = jdbc.queryForObject(
                "SELECT COALESCE(MAX(version_no), 0) FROM bid_writing_chapter_version WHERE chapter_id = ?",
                Integer.class, chapterId);
        return (max == null ? 0 : max) + 1;
    }

    public Version insertVersion(String tenantId, String projectId, String draftId, String chapterId,
            int versionNo, String content, int wordCount, String evidenceJson, String changeSource,
            String instruction, String modelSummary, String createdBy) {
        String versionId = newId("wvr_");
        jdbc.update("""
                INSERT INTO bid_writing_chapter_version
                  (version_id, chapter_id, draft_id, tenant_id, project_id, version_no, content, word_count,
                   evidence_json, change_source, instruction, model_summary, created_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, versionId, chapterId, draftId, tenantId, projectId, versionNo, content, wordCount,
                evidenceJson, changeSource, instruction, modelSummary, createdBy);
        return findVersion(chapterId, versionId).orElseThrow(
                () -> new IllegalStateException("章节版本写入后读取失败：" + versionId));
    }

    public Optional<Version> findVersion(String chapterId, String versionId) {
        if (versionId == null || versionId.isBlank()) {
            return Optional.empty();
        }
        return jdbc.query("SELECT * FROM bid_writing_chapter_version WHERE chapter_id = ? AND version_id = ?",
                BidWritingStore::mapVersion, chapterId, versionId).stream().findFirst();
    }

    public List<Version> listVersions(String chapterId, int limit) {
        return jdbc.query("SELECT * FROM bid_writing_chapter_version WHERE chapter_id = ?"
                + " ORDER BY version_no DESC LIMIT ?", BidWritingStore::mapVersion, chapterId, limit);
    }

    @Transactional
    public int replaceIssues(String tenantId, String projectId, String draftId, List<IssueDraft> issues) {
        jdbc.update("DELETE FROM bid_writing_issue WHERE tenant_id = ? AND project_id = ? AND draft_id = ?",
                tenantId, projectId, draftId);
        if (issues == null || issues.isEmpty()) {
            return 0;
        }
        List<Object[]> batch = new ArrayList<>(issues.size());
        for (IssueDraft issue : issues) {
            batch.add(new Object[] {
                    newId("wis_"), draftId, issue.chapterId(), tenantId, projectId, issue.issueType(),
                    issue.severity(), issue.issueText(), issue.evidence()
            });
        }
        jdbc.batchUpdate("""
                INSERT INTO bid_writing_issue
                  (issue_id, draft_id, chapter_id, tenant_id, project_id, issue_type, severity, issue_text,
                   evidence, status)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'open')
                """, batch);
        return batch.size();
    }

    public List<Issue> listIssues(String draftId) {
        return jdbc.query("SELECT * FROM bid_writing_issue WHERE draft_id = ?"
                + " ORDER BY FIELD(severity, 'HIGH', 'MEDIUM', 'LOW'), created_at DESC, issue_id",
                BidWritingStore::mapIssue, draftId);
    }

    private static Draft mapDraft(ResultSet rs, int rowNum) throws SQLException {
        return new Draft(rs.getString("draft_id"), rs.getString("tenant_id"), rs.getString("project_id"),
                rs.getString("subject"), rs.getString("title"), rs.getString("status"),
                rs.getString("outline_source"), rs.getString("outline_notes"),
                rs.getString("created_by_name"), time(rs.getTimestamp("created_at")));
    }

    private static Fact mapFact(ResultSet rs, int rowNum) throws SQLException {
        return new Fact(rs.getString("fact_id"), rs.getString("draft_id"), rs.getString("fact_key"),
                rs.getString("fact_label"), rs.getString("fact_value"), rs.getString("status"),
                rs.getString("source"));
    }

    private static Chapter mapChapter(ResultSet rs, int rowNum) throws SQLException {
        return new Chapter(rs.getString("chapter_id"), rs.getString("draft_id"), rs.getString("title"),
                rs.getString("chapter_type"), rs.getInt("sort_order"), rs.getString("status"),
                rs.getInt("target_words"), rs.getString("brief"), rs.getString("template_source"),
                rs.getString("template_locator"), rs.getString("current_version_id"),
                rs.getInt("needs_review") == 1);
    }

    private static Version mapVersion(ResultSet rs, int rowNum) throws SQLException {
        return new Version(rs.getString("version_id"), rs.getString("chapter_id"), rs.getInt("version_no"),
                rs.getString("content"), rs.getInt("word_count"), rs.getString("evidence_json"),
                rs.getString("change_source"), rs.getString("instruction"), rs.getString("model_summary"),
                rs.getString("created_by"), time(rs.getTimestamp("created_at")));
    }

    private static Issue mapIssue(ResultSet rs, int rowNum) throws SQLException {
        return new Issue(rs.getString("issue_id"), rs.getString("chapter_id"), rs.getString("issue_type"),
                rs.getString("severity"), rs.getString("issue_text"), rs.getString("evidence"),
                rs.getString("status"), time(rs.getTimestamp("created_at")));
    }

    private static String time(Timestamp ts) {
        return ts == null ? "" : ts.toLocalDateTime().toString().replace('T', ' ');
    }

    private static String newId(String prefix) {
        return prefix + UUID.randomUUID().toString().replace("-", "").substring(0, 22);
    }
}
