package com.inloe.poc.bid.supplier;

import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * 供应商内部资料库与资质台账存取。
 * 所有查询按 tenant_id + supplier_subject 收口，跨主体资料视为不存在。
 */
@Repository
public class SupplierMaterialStore {

    private final JdbcTemplate jdbc;

    public SupplierMaterialStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record Material(String materialId, String tenantId, String supplierSubject, String materialType,
            String title, String filename, String contentType, long sizeBytes, String sha256, String storageKey,
            String parseStatus, String parseError, String parsedText, Integer pageCount, int chunkCount,
            String kbDocumentId, String kbKnowledgebaseId, String kbProjectId, String kbSyncStatus,
            String createdBy, String createdByName, String createdAt, String updatedAt) {
    }

    public record ChunkDraft(int seq, String kind, String locator, String text, int charCount) {
    }

    public record Chunk(String chunkId, String materialId, String materialType, String materialTitle,
            String filename, String kbDocumentId, String supplierSubject, int seq, String kind,
            String locator, String text, int charCount) {
    }

    public record Qualification(String qualificationId, String tenantId, String supplierSubject,
            String materialType, String name, String certNo, String issuer, String levelOrScope,
            LocalDate validFrom, LocalDate validTo, String status, String sourceMaterialId, String assetId,
            String fieldsJson, String verifiedBy, String verifiedAt, String createdBy, String createdAt,
            String updatedAt) {
    }

    public record QualificationInput(String materialType, String name, String certNo, String issuer,
            String levelOrScope, LocalDate validFrom, LocalDate validTo, String status,
            String sourceMaterialId, String assetId, String fieldsJson) {
    }

    public void insertMaterial(String materialId, String tenantId, String supplierSubject, String materialType,
            String title, String filename, String contentType, long sizeBytes, String sha256, String storageKey,
            String createdBy, String createdByName) {
        jdbc.update("""
                INSERT INTO supplier_material_doc
                  (material_id, tenant_id, supplier_subject, material_type, title, filename, content_type,
                   size_bytes, sha256, storage_key, parse_status, kb_sync_status, created_by, created_by_name)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'PARSING', 'UNREGISTERED', ?, ?)
                """, materialId, tenantId, supplierSubject, materialType, title, filename, contentType,
                sizeBytes, sha256, storageKey, createdBy, createdByName);
    }

    public void markMaterialParsed(String tenantId, String supplierSubject, String materialId,
            String parseStatus, String parseError, String parsedText, Integer pageCount, int chunkCount) {
        jdbc.update("""
                UPDATE supplier_material_doc
                SET parse_status = ?, parse_error = ?, parsed_text = ?, page_count = ?, chunk_count = ?
                WHERE tenant_id = ? AND supplier_subject = ? AND material_id = ?
                """, parseStatus, parseError, parsedText, pageCount, chunkCount,
                tenantId, supplierSubject, materialId);
    }

    public int updateKbMapping(String tenantId, String supplierSubject, String materialId,
            String kbDocumentId, String kbKnowledgebaseId, String kbProjectId, String kbSyncStatus) {
        return jdbc.update("""
                UPDATE supplier_material_doc
                SET kb_document_id = NULLIF(?, ''), kb_knowledgebase_id = NULLIF(?, ''),
                    kb_project_id = NULLIF(?, ''), kb_sync_status = ?
                WHERE tenant_id = ? AND supplier_subject = ? AND material_id = ?
                """, kbDocumentId, kbKnowledgebaseId, kbProjectId, kbSyncStatus,
                tenantId, supplierSubject, materialId);
    }

    public Optional<Material> findMaterial(String tenantId, String supplierSubject, String materialId) {
        return jdbc.query("SELECT * FROM supplier_material_doc"
                        + " WHERE tenant_id = ? AND supplier_subject = ? AND material_id = ?",
                SupplierMaterialStore::mapMaterial, tenantId, supplierSubject, materialId).stream().findFirst();
    }

    public List<Material> listMaterials(String tenantId, String supplierSubject, String materialType, int limit) {
        StringBuilder sql = new StringBuilder("SELECT * FROM supplier_material_doc"
                + " WHERE tenant_id = ? AND supplier_subject = ?");
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        args.add(supplierSubject);
        if (materialType != null && !materialType.isBlank()) {
            sql.append(" AND material_type = ?");
            args.add(materialType);
        }
        sql.append(" ORDER BY created_at DESC, material_id DESC LIMIT ?");
        args.add(limit);
        return jdbc.query(sql.toString(), SupplierMaterialStore::mapMaterial, args.toArray());
    }

    public List<String> listSubjects(String tenantId, int limit) {
        return jdbc.queryForList("""
                SELECT supplier_subject FROM (
                  SELECT supplier_subject, MAX(created_at) AS latest FROM supplier_material_doc
                  WHERE tenant_id = ? GROUP BY supplier_subject
                  UNION ALL
                  SELECT supplier_subject, MAX(updated_at) AS latest FROM supplier_qualification
                  WHERE tenant_id = ? GROUP BY supplier_subject
                ) t GROUP BY supplier_subject ORDER BY MAX(latest) DESC LIMIT ?
                """, String.class, tenantId, tenantId, limit);
    }

    @Transactional
    public int replaceChunks(String tenantId, String supplierSubject, String materialId,
            List<ChunkDraft> chunks) {
        jdbc.update("DELETE FROM supplier_material_chunk"
                        + " WHERE tenant_id = ? AND supplier_subject = ? AND material_id = ?",
                tenantId, supplierSubject, materialId);
        if (chunks == null || chunks.isEmpty()) {
            return 0;
        }
        List<Object[]> batch = new ArrayList<>(chunks.size());
        for (ChunkDraft c : chunks) {
            batch.add(new Object[] {
                    newId("smc_"), materialId, tenantId, supplierSubject, c.seq(), c.kind(),
                    c.locator(), c.text(), c.charCount()
            });
        }
        jdbc.batchUpdate("""
                INSERT INTO supplier_material_chunk
                  (chunk_id, material_id, tenant_id, supplier_subject, seq, kind, locator, text, char_count)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, batch);
        return batch.size();
    }

    public List<Chunk> listChunksForEvidence(String tenantId, String supplierSubject, int limit) {
        return jdbc.query("""
                SELECT c.chunk_id, c.material_id, m.material_type, m.title, m.filename, m.kb_document_id,
                       c.supplier_subject, c.seq, c.kind, c.locator, c.text, c.char_count
                FROM supplier_material_chunk c
                JOIN supplier_material_doc m
                  ON m.material_id = c.material_id
                 AND m.tenant_id = c.tenant_id
                 AND m.supplier_subject = c.supplier_subject
                WHERE c.tenant_id = ? AND c.supplier_subject = ? AND m.parse_status = 'PARSED'
                ORDER BY m.created_at DESC, c.seq ASC
                LIMIT ?
                """, SupplierMaterialStore::mapChunk, tenantId, supplierSubject, limit);
    }

    public Optional<Qualification> findQualification(String tenantId, String supplierSubject,
            String qualificationId) {
        return jdbc.query("SELECT * FROM supplier_qualification"
                        + " WHERE tenant_id = ? AND supplier_subject = ? AND qualification_id = ?",
                SupplierMaterialStore::mapQualification, tenantId, supplierSubject, qualificationId)
                .stream().findFirst();
    }

    public List<Qualification> listQualifications(String tenantId, String supplierSubject) {
        return jdbc.query("""
                SELECT * FROM supplier_qualification
                WHERE tenant_id = ? AND supplier_subject = ?
                ORDER BY (status = 'active') DESC, valid_to IS NULL DESC, valid_to ASC, created_at DESC
                """, SupplierMaterialStore::mapQualification, tenantId, supplierSubject);
    }

    public Qualification saveQualification(String qualificationId, String tenantId, String supplierSubject,
            QualificationInput input, String actor) {
        if (qualificationId == null || qualificationId.isBlank()) {
            String id = newId("sql_");
            jdbc.update("""
                    INSERT INTO supplier_qualification
                      (qualification_id, tenant_id, supplier_subject, material_type, name, cert_no, issuer,
                       level_or_scope, valid_from, valid_to, status, source_material_id, asset_id,
                       fields_json, created_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, id, tenantId, supplierSubject, input.materialType(), input.name(),
                    input.certNo(), input.issuer(), input.levelOrScope(),
                    input.validFrom() == null ? null : Date.valueOf(input.validFrom()),
                    input.validTo() == null ? null : Date.valueOf(input.validTo()),
                    input.status(), input.sourceMaterialId(), input.assetId(), input.fieldsJson(), actor);
            return findQualification(tenantId, supplierSubject, id)
                    .orElseThrow(() -> new IllegalStateException("资质写入后读取失败：" + id));
        }
        int updated = jdbc.update("""
                UPDATE supplier_qualification
                SET material_type = ?, name = ?, cert_no = ?, issuer = ?, level_or_scope = ?,
                    valid_from = ?, valid_to = ?, status = ?, source_material_id = ?, asset_id = ?,
                    fields_json = ?, verified_by = ?, verified_at = CURRENT_TIMESTAMP(3)
                WHERE tenant_id = ? AND supplier_subject = ? AND qualification_id = ?
                """, input.materialType(), input.name(), input.certNo(), input.issuer(),
                input.levelOrScope(), input.validFrom() == null ? null : Date.valueOf(input.validFrom()),
                input.validTo() == null ? null : Date.valueOf(input.validTo()),
                input.status(), input.sourceMaterialId(), input.assetId(), input.fieldsJson(),
                actor, tenantId, supplierSubject, qualificationId);
        if (updated == 0) {
            throw new IllegalStateException("资质不存在或不属于当前投标人：" + qualificationId);
        }
        return findQualification(tenantId, supplierSubject, qualificationId)
                .orElseThrow(() -> new IllegalStateException("资质更新后读取失败：" + qualificationId));
    }

    public int deleteQualification(String tenantId, String supplierSubject, String qualificationId) {
        return jdbc.update("DELETE FROM supplier_qualification"
                        + " WHERE tenant_id = ? AND supplier_subject = ? AND qualification_id = ?",
                tenantId, supplierSubject, qualificationId);
    }

    private static Material mapMaterial(ResultSet rs, int rowNum) throws SQLException {
        return new Material(
                rs.getString("material_id"),
                rs.getString("tenant_id"),
                rs.getString("supplier_subject"),
                rs.getString("material_type"),
                rs.getString("title"),
                rs.getString("filename"),
                rs.getString("content_type"),
                rs.getLong("size_bytes"),
                rs.getString("sha256"),
                rs.getString("storage_key"),
                rs.getString("parse_status"),
                rs.getString("parse_error"),
                rs.getString("parsed_text"),
                (Integer) rs.getObject("page_count"),
                rs.getInt("chunk_count"),
                rs.getString("kb_document_id"),
                rs.getString("kb_knowledgebase_id"),
                rs.getString("kb_project_id"),
                rs.getString("kb_sync_status"),
                rs.getString("created_by"),
                rs.getString("created_by_name"),
                time(rs.getTimestamp("created_at")),
                time(rs.getTimestamp("updated_at")));
    }

    private static Chunk mapChunk(ResultSet rs, int rowNum) throws SQLException {
        return new Chunk(
                rs.getString("chunk_id"),
                rs.getString("material_id"),
                rs.getString("material_type"),
                rs.getString("title"),
                rs.getString("filename"),
                rs.getString("kb_document_id"),
                rs.getString("supplier_subject"),
                rs.getInt("seq"),
                rs.getString("kind"),
                rs.getString("locator"),
                rs.getString("text"),
                rs.getInt("char_count"));
    }

    private static Qualification mapQualification(ResultSet rs, int rowNum) throws SQLException {
        Date from = rs.getDate("valid_from");
        Date to = rs.getDate("valid_to");
        return new Qualification(
                rs.getString("qualification_id"),
                rs.getString("tenant_id"),
                rs.getString("supplier_subject"),
                rs.getString("material_type"),
                rs.getString("name"),
                rs.getString("cert_no"),
                rs.getString("issuer"),
                rs.getString("level_or_scope"),
                from == null ? null : from.toLocalDate(),
                to == null ? null : to.toLocalDate(),
                rs.getString("status"),
                rs.getString("source_material_id"),
                rs.getString("asset_id"),
                rs.getString("fields_json"),
                rs.getString("verified_by"),
                time(rs.getTimestamp("verified_at")),
                rs.getString("created_by"),
                time(rs.getTimestamp("created_at")),
                time(rs.getTimestamp("updated_at")));
    }

    private static String time(Timestamp ts) {
        if (ts == null) {
            return null;
        }
        return ts.toLocalDateTime().withNano(0).toString().replace('T', ' ');
    }

    private static String newId(String prefix) {
        return prefix + UUID.randomUUID().toString().replace("-", "").substring(0, 22);
    }
}
