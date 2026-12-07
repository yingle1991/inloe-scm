package com.inloe.poc.bid;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.inloe.poc.bid.clause.BidClauseBlock;
import com.inloe.poc.bid.parse.BidParsedBlock;
import com.inloe.poc.bid.response.BidEvidenceBlock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * bid_block 存取：解析产物整篇替换（同文档重解析幂等），查询按项目收口。
 * 唯一键 (document_id, seq) 保证同一文档内序号不重复。
 */
@Repository
public class BidBlockStore {

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public BidBlockStore(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    /** 整篇替换：先删后批量插入，两步在同一事务内，失败不留下半篇块。 */
    @Transactional
    public int replaceBlocks(String tenantId, String projectId, String documentId, List<BidParsedBlock> blocks) {
        jdbc.update("DELETE FROM bid_block WHERE tenant_id = ? AND project_id = ? AND document_id = ?",
                tenantId, projectId, documentId);
        if (blocks == null || blocks.isEmpty()) {
            return 0;
        }
        List<Object[]> batch = new ArrayList<>(blocks.size());
        for (BidParsedBlock block : blocks) {
            batch.add(new Object[] {
                    newBlockId(),
                    tenantId,
                    projectId,
                    documentId,
                    block.seq(),
                    block.kind(),
                    block.style(),
                    block.level(),
                    block.chapter(),
                    block.section(),
                    block.page(),
                    block.tableIndex(),
                    block.rowIndex(),
                    block.text(),
                    block.charCount(),
                    cellsJson(block.cells()),
                    block.locator(),
                    block.sourceHash()
            });
        }
        jdbc.batchUpdate(
                """
                INSERT INTO bid_block
                  (block_id, tenant_id, project_id, document_id, seq, kind, style, level,
                   chapter, section, page, table_index, row_index, `text`, char_count, cells,
                   locator, source_hash)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                batch);
        return batch.size();
    }

    public Map<String, Object> query(String tenantId, String projectId, String documentId,
            String kind, String chapter, String query, int offset, int limit) {
        StringBuilder where = new StringBuilder(" WHERE tenant_id = ? AND project_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        args.add(projectId);
        if (documentId != null && !documentId.isBlank()) {
            where.append(" AND document_id = ?");
            args.add(documentId);
        }
        if (kind != null && !kind.isBlank()) {
            where.append(" AND kind = ?");
            args.add(kind);
        }
        if (chapter != null && !chapter.isBlank()) {
            where.append(" AND LOCATE(?, chapter) > 0");
            args.add(chapter);
        }
        if (query != null && !query.isBlank()) {
            where.append(" AND LOCATE(?, `text`) > 0");
            args.add(query);
        }

        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM bid_block" + where, Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(limit);
        pageArgs.add(offset);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT block_id, document_id, seq, kind, style, level, chapter, section, page,"
                        + " table_index, row_index, `text`, char_count, locator FROM bid_block"
                        + where + " ORDER BY document_id, seq LIMIT ? OFFSET ?",
                pageArgs.toArray());

        List<Map<String, Object>> blocks = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            Map<String, Object> block = new LinkedHashMap<>();
            block.put("blockId", row.get("block_id"));
            block.put("documentId", row.get("document_id"));
            block.put("seq", row.get("seq"));
            block.put("kind", row.get("kind"));
            block.put("style", row.get("style"));
            block.put("level", row.get("level"));
            block.put("chapter", row.get("chapter"));
            block.put("section", row.get("section"));
            block.put("page", row.get("page"));
            block.put("tableIndex", row.get("table_index"));
            block.put("rowIndex", row.get("row_index"));
            block.put("text", row.get("text"));
            block.put("charCount", row.get("char_count"));
            block.put("locator", row.get("locator"));
            blocks.add(block);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", total == null ? 0L : total);
        result.put("offset", offset);
        result.put("limit", limit);
        result.put("blocks", blocks);
        return result;
    }

    public int countByDocument(String tenantId, String projectId, String documentId) {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM bid_block WHERE tenant_id = ? AND project_id = ? AND document_id = ?",
                Long.class, tenantId, projectId, documentId);
        return count == null ? 0 : count.intValue();
    }

    /** 归口引擎读整篇块：带 cells（前附表/评分表的条款号与编列内容都在单元格里）。 */
    public List<BidClauseBlock> listForCategorize(String tenantId, String projectId, String documentId,
            int limit) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT seq, kind, `text`, chapter, section, page, locator, source_hash, cells FROM bid_block"
                        + " WHERE tenant_id = ? AND project_id = ? AND document_id = ?"
                        + " ORDER BY seq LIMIT ?",
                tenantId, projectId, documentId, limit);
        List<BidClauseBlock> blocks = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            blocks.add(new BidClauseBlock(
                    ((Number) row.get("seq")).intValue(),
                    (String) row.get("kind"),
                    (String) row.get("text"),
                    (String) row.get("chapter"),
                    (String) row.get("section"),
                    row.get("page") == null ? null : ((Number) row.get("page")).intValue(),
                    (String) row.get("locator"),
                    (String) row.get("source_hash"),
                    readCells((String) row.get("cells"))));
        }
        return blocks;
    }

    /** 评判引擎读成套证据：一次查多份同投标人的文件，块仍带 document_id 以便回指。 */
    public List<BidEvidenceBlock> listForResponse(String tenantId, String projectId,
            List<String> documentIds, int limit) {
        if (documentIds == null || documentIds.isEmpty()) {
            return List.of();
        }
        String placeholders = String.join(",", java.util.Collections.nCopies(documentIds.size(), "?"));
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        args.add(projectId);
        args.addAll(documentIds);
        args.add(limit);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT seq, document_id, kind, `text`, chapter, section, page, locator, source_hash"
                        + " FROM bid_block WHERE tenant_id = ? AND project_id = ?"
                        + " AND document_id IN (" + placeholders + ")"
                        + " ORDER BY document_id, seq LIMIT ?",
                args.toArray());
        List<BidEvidenceBlock> blocks = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            blocks.add(new BidEvidenceBlock(
                    ((Number) row.get("seq")).intValue(),
                    (String) row.get("document_id"),
                    (String) row.get("kind"),
                    (String) row.get("text"),
                    (String) row.get("chapter"),
                    (String) row.get("section"),
                    row.get("page") == null ? null : ((Number) row.get("page")).intValue(),
                    (String) row.get("locator"),
                    (String) row.get("source_hash")));
        }
        return blocks;
    }

    /** 招标基准来源块（招标文件/补遗/澄清）：投标人识别拿它建「不是投标人」的反向名单。 */
    public List<Map<String, Object>> textsForKinds(String tenantId, String projectId,
            List<String> kinds, int limit) {
        if (kinds == null || kinds.isEmpty()) {
            return List.of();
        }
        String placeholders = String.join(",", java.util.Collections.nCopies(kinds.size(), "?"));
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        args.add(projectId);
        args.addAll(kinds);
        args.add(limit);
        return jdbc.queryForList(
                "SELECT b.document_id, b.seq, b.kind, b.`text`, b.chapter, b.locator"
                        + " FROM bid_block b JOIN bid_document d"
                        + " ON d.document_id = b.document_id AND d.tenant_id = b.tenant_id AND d.project_id = b.project_id"
                        + " WHERE b.tenant_id = ? AND b.project_id = ? AND d.kind IN (" + placeholders + ")"
                        + " ORDER BY b.document_id, b.seq LIMIT ?",
                args.toArray());
    }

    private List<String> readCells(String json) {        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json,
                    objectMapper.getTypeFactory().constructCollectionType(List.class, String.class));
        } catch (JsonProcessingException e) {
            return List.of();
        }
    }

    private String cellsJson(List<String> cells) {
        if (cells == null || cells.isEmpty()) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(cells);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("单元格序列化失败", e);
        }
    }

    private static String newBlockId() {
        String hex = UUID.randomUUID().toString().replace("-", "");
        return "blk_" + hex.substring(0, 22);
    }
}
