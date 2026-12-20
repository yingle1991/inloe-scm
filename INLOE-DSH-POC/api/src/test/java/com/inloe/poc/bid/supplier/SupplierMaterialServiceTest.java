package com.inloe.poc.bid.supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.inloe.poc.bid.parse.BidDocumentParser;
import com.inloe.poc.bid.parse.BidParseResult;
import com.inloe.poc.bid.parse.BidParsedBlock;
import com.inloe.poc.bid.supplier.SupplierMaterialStore.ChunkDraft;
import com.inloe.poc.bid.supplier.SupplierMaterialStore.Material;
import com.inloe.poc.bid.supplier.SupplierMaterialStore.Qualification;
import com.inloe.poc.bid.supplier.SupplierMaterialStore.QualificationInput;
import com.inloe.poc.storage.ObjectStorageClient;
import com.inloe.poc.storage.ObjectStorageProperties;
import com.inloe.poc.storage.ObjectStorageService;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;

class SupplierMaterialServiceTest {

    private static final String TENANT = "tenant_001";
    private static final String SUBJECT = "众聘帮（天津）人力资源有限公司";

    @SuppressWarnings("unchecked")
    private static ObjectProvider<ObjectStorageService> provider(ObjectStorageService service) {
        ObjectProvider<ObjectStorageService> p = mock(ObjectProvider.class);
        when(p.getIfAvailable()).thenReturn(service);
        return p;
    }

    @SuppressWarnings("unchecked")
    private static ObjectProvider<ObjectStorageProperties> props(ObjectStorageProperties value) {
        ObjectProvider<ObjectStorageProperties> p = mock(ObjectProvider.class);
        when(p.getIfAvailable()).thenReturn(value);
        return p;
    }

    private static ObjectStorageProperties storageProps(long maxBytes) {
        return new ObjectStorageProperties(true, "http://127.0.0.1:9000", null, "us-east-1",
                "inloe-test", "ak", "sk", true, 600, maxBytes);
    }

    private static BidParsedBlock block(int seq, String text, String locator) {
        return new BidParsedBlock(seq, "paragraph", null, null, null, null, 1, null, null,
                text, text.length(), List.of(), "hash", locator);
    }

    private static Material material(String kbDocId) {
        return new Material("smat_1", TENANT, SUBJECT, "qualification", "营业执照", "license.txt",
                "text/plain", 12L, "sha", "tenant_001/_supplier/materials/smat_1", "PARSED", null,
                "统一社会信用代码", 1, 1, kbDocId, kbDocId == null ? null : "kb_1", null,
                kbDocId == null ? "UNREGISTERED" : "REGISTERED", "user_001", "测试SUPPLIER",
                "2026-12-20 10:00:00", "2026-12-20 10:00:00");
    }

    @Test
    void uploadStoresParsesAndPersistsChunks() {
        SupplierMaterialStore store = mock(SupplierMaterialStore.class);
        ObjectStorageService storage = mock(ObjectStorageService.class);
        BidDocumentParser parser = mock(BidDocumentParser.class);
        byte[] bytes = "营业执照 统一社会信用代码".getBytes(StandardCharsets.UTF_8);
        when(parser.parse(any(), eq("license.txt"), eq("text/plain"))).thenReturn(new BidParseResult(
                "txt", List.of(block(0, "营业执照", "第1行"), block(1, "统一社会信用代码 91110000", "第2行")),
                Map.of("pages", 1), List.of(), List.of()));
        when(storage.headSupplier(eq(TENANT), anyString()))
                .thenReturn(new ObjectStorageClient.ObjectStat(bytes.length, "text/plain", "etag"));
        SupplierMaterialService service = new SupplierMaterialService(store, provider(storage),
                props(storageProps(10_000)), parser);

        Map<String, Object> result = service.upload(TENANT, SUBJECT, "qualification", "营业执照",
                bytes, "license.txt", "user_001", "测试SUPPLIER");

        assertThat(result.get("parseStatus")).isEqualTo("PARSED");
        assertThat(result.get("chunkCount")).isEqualTo(2);
        verify(store).insertMaterial(eq(String.valueOf(result.get("materialId"))), eq(TENANT), eq(SUBJECT),
                eq("qualification"), eq("营业执照"), eq("license.txt"), eq("text/plain"),
                eq((long) bytes.length), anyString(), eq("tenant_001/_supplier/materials/"
                        + result.get("materialId")), eq("user_001"), eq("测试SUPPLIER"));
        verify(storage).putSupplier(eq(TENANT), anyString(), eq(bytes), eq("text/plain"));
        ArgumentCaptor<List<ChunkDraft>> chunks = ArgumentCaptor.forClass(List.class);
        verify(store).replaceChunks(eq(TENANT), eq(SUBJECT), eq(String.valueOf(result.get("materialId"))),
                chunks.capture());
        assertThat(chunks.getValue()).hasSize(2);
        assertThat(chunks.getValue().get(0).seq()).isZero();
        assertThat(chunks.getValue().get(0).text()).isEqualTo("营业执照");
        assertThat(chunks.getValue().get(0).locator()).isEqualTo("第1行");
        verify(store).markMaterialParsed(eq(TENANT), eq(SUBJECT), eq(String.valueOf(result.get("materialId"))),
                eq("PARSED"), eq(null), anyString(), eq(1), eq(2));
    }

    @Test
    void uploadMarksFailedWhenParserThrowsAndDoesNotPropagate() {
        SupplierMaterialStore store = mock(SupplierMaterialStore.class);
        ObjectStorageService storage = mock(ObjectStorageService.class);
        BidDocumentParser parser = mock(BidDocumentParser.class);
        byte[] bytes = "broken".getBytes(StandardCharsets.UTF_8);
        when(parser.parse(any(), anyString(), anyString())).thenThrow(new IllegalStateException("解析器不可用"));
        when(storage.headSupplier(eq(TENANT), anyString()))
                .thenReturn(new ObjectStorageClient.ObjectStat(bytes.length, "text/plain", "etag"));
        SupplierMaterialService service = new SupplierMaterialService(store, provider(storage),
                props(storageProps(10_000)), parser);

        Map<String, Object> result = service.upload(TENANT, SUBJECT, "other", null,
                bytes, "scan.txt", "user_001", "测试SUPPLIER");

        assertThat(result.get("parseStatus")).isEqualTo("FAILED");
        assertThat(String.valueOf(result.get("parseError"))).contains("解析器不可用");
        verify(store, never()).replaceChunks(any(), any(), any(), any());
        verify(store).markMaterialParsed(any(), any(), any(), eq("FAILED"), anyString(), eq(null), eq(null), eq(0));
    }

    @Test
    void uploadRejectsWhenObjectStorageMissingOrFileTypeUnsupported() {
        SupplierMaterialStore store = mock(SupplierMaterialStore.class);
        BidDocumentParser parser = mock(BidDocumentParser.class);
        SupplierMaterialService disabled = new SupplierMaterialService(store, provider(null),
                props(storageProps(10_000)), parser);
        assertThatThrownBy(() -> disabled.upload(TENANT, SUBJECT, "qualification", "营业执照",
                "abc".getBytes(StandardCharsets.UTF_8), "license.txt", "user_001", "测试SUPPLIER"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("对象存储未启用");

        ObjectStorageService storage = mock(ObjectStorageService.class);
        SupplierMaterialService service = new SupplierMaterialService(store, provider(storage),
                props(storageProps(10_000)), parser);
        assertThatThrownBy(() -> service.upload(TENANT, SUBJECT, "qualification", "扫描件",
                "abc".getBytes(StandardCharsets.UTF_8), "scan.jpg", "user_001", "测试SUPPLIER"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("图片/OCR");
        assertThatThrownBy(() -> service.upload(TENANT, SUBJECT, "qualification", "旧版",
                "abc".getBytes(StandardCharsets.UTF_8), "old.doc", "user_001", "测试SUPPLIER"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(".docx");
        assertThatThrownBy(() -> service.upload(TENANT, SUBJECT, "qualification", "空文件",
                new byte[0], "empty.txt", "user_001", "测试SUPPLIER"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("文件内容为空");
        verifyNoInteractions(store);
    }

    @Test
    void registerKbMappingRequiresExistingMaterialOfSameSubject() {
        SupplierMaterialStore store = mock(SupplierMaterialStore.class);
        ObjectStorageService storage = mock(ObjectStorageService.class);
        BidDocumentParser parser = mock(BidDocumentParser.class);
        SupplierMaterialService service = new SupplierMaterialService(store, provider(storage),
                props(storageProps(10_000)), parser);
        when(store.findMaterial(TENANT, SUBJECT, "smat_1")).thenReturn(Optional.of(material(null)));
        when(store.updateKbMapping(TENANT, SUBJECT, "smat_1", "doc_001", "kb_001", "proj_qf", "REGISTERED"))
                .thenReturn(1);
        Material mapped = material("doc_001");
        when(store.findMaterial(TENANT, SUBJECT, "smat_1")).thenReturn(Optional.of(material(null)))
                .thenReturn(Optional.of(mapped));

        Material updated = service.registerKbMapping(TENANT, SUBJECT, "smat_1", "doc_001", "kb_001", "proj_qf");
        assertThat(updated.kbDocumentId()).isEqualTo("doc_001");
        assertThat(updated.kbSyncStatus()).isEqualTo("REGISTERED");

        when(store.findMaterial(TENANT, SUBJECT, "smat_other")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.registerKbMapping(TENANT, SUBJECT, "smat_other", "doc_002", null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不属于当前投标人");
        assertThatThrownBy(() -> service.registerKbMapping(TENANT, SUBJECT, "smat_1", " ", null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("kb_document_id");
    }

    @Test
    void saveQualificationValidatesDatesStatusAndSourceMaterial() {
        SupplierMaterialStore store = mock(SupplierMaterialStore.class);
        ObjectStorageService storage = mock(ObjectStorageService.class);
        BidDocumentParser parser = mock(BidDocumentParser.class);
        SupplierMaterialService service = new SupplierMaterialService(store, provider(storage),
                props(storageProps(10_000)), parser);
        Qualification saved = new Qualification("sql_1", TENANT, SUBJECT, "qualification", "建筑业企业资质",
                "D123", "住建委", "一级", LocalDate.of(2026, 1, 1), LocalDate.of(2027, 12, 31),
                "active", null, null, null, "user_001", "2026-12-20 10:00:00", "user_001",
                "2026-12-20 10:00:00", "2026-12-20 10:00:00");
        when(store.saveQualification(eq(null), eq(TENANT), eq(SUBJECT), any(QualificationInput.class), eq("user_001")))
                .thenReturn(saved);

        Qualification result = service.saveQualification(TENANT, SUBJECT, null, "qualification",
                " 建筑业企业资质 ", "D123", "住建委", "一级", LocalDate.of(2026, 1, 1),
                LocalDate.of(2027, 12, 31), null, null, null, null, "user_001");
        assertThat(result.qualificationId()).isEqualTo("sql_1");
        ArgumentCaptor<QualificationInput> input = ArgumentCaptor.forClass(QualificationInput.class);
        verify(store).saveQualification(eq(null), eq(TENANT), eq(SUBJECT), input.capture(), eq("user_001"));
        assertThat(input.getValue().name()).isEqualTo("建筑业企业资质");
        assertThat(input.getValue().status()).isEqualTo("active");

        assertThatThrownBy(() -> service.saveQualification(TENANT, SUBJECT, null, "qualification",
                "证书", null, null, null, LocalDate.of(2027, 1, 2), LocalDate.of(2027, 1, 1),
                "active", null, null, null, "user_001"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("开始日期不能晚于截止日期");
        assertThatThrownBy(() -> service.saveQualification(TENANT, SUBJECT, null, "qualification",
                "证书", null, null, null, null, null, "unknown", null, null, null, "user_001"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("active/expired/revoked/draft");
        when(store.findMaterial(TENANT, SUBJECT, "smat_x")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.saveQualification(TENANT, SUBJECT, null, "qualification",
                "证书", null, null, null, null, null, "active", "smat_x", null, null, "user_001"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("来源内部资料不存在");
        assertThatThrownBy(() -> service.saveQualification(TENANT, SUBJECT, null, "qualification",
                " ", null, null, null, null, null, "active", null, null, null, "user_001"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("名称不能为空");
    }

    @Test
    void viewSummarizesMaterialsAndQualificationValidity() {
        SupplierMaterialStore store = mock(SupplierMaterialStore.class);
        ObjectStorageService storage = mock(ObjectStorageService.class);
        BidDocumentParser parser = mock(BidDocumentParser.class);
        SupplierMaterialService service = new SupplierMaterialService(store, provider(storage),
                props(storageProps(10_000)), parser);
        when(store.listMaterials(TENANT, SUBJECT, null, 200)).thenReturn(List.of(
                material("doc_001"), material(null)));
        List<Qualification> qualifications = new ArrayList<>();
        LocalDate today = LocalDate.of(2026, 12, 20);
        qualifications.add(new Qualification("sql_active", TENANT, SUBJECT, "qualification", "有效证书",
                "C1", "机关", "一级", today.minusYears(1), today.plusYears(1), "active", null, null,
                null, null, null, "u", "2026-01-01 00:00:00", "2026-01-01 00:00:00"));
        qualifications.add(new Qualification("sql_expiring", TENANT, SUBJECT, "certification", "临期证书",
                "C2", "机关", null, today.minusYears(1), today.plusDays(10), "active", null, null,
                null, null, null, "u", "2026-01-01 00:00:00", "2026-01-01 00:00:00"));
        qualifications.add(new Qualification("sql_expired", TENANT, SUBJECT, "qualification", "过期证书",
                "C3", "机关", null, today.minusYears(2), today.minusDays(1), "active", null, null,
                null, null, null, "u", "2026-01-01 00:00:00", "2026-01-01 00:00:00"));
        qualifications.add(new Qualification("sql_revoked", TENANT, SUBJECT, "qualification", "吊销证书",
                "C4", "机关", null, null, null, "revoked", null, null,
                null, null, null, "u", "2026-01-01 00:00:00", "2026-01-01 00:00:00"));
        qualifications.add(new Qualification("sql_draft", TENANT, SUBJECT, "qualification", "草稿证书",
                "C5", "机关", null, null, null, "draft", null, null,
                null, null, null, "u", "2026-01-01 00:00:00", "2026-01-01 00:00:00"));
        when(store.listQualifications(TENANT, SUBJECT)).thenReturn(qualifications);

        Map<String, Object> view = service.view(TENANT, SUBJECT, today);
        Map<?, ?> summary = (Map<?, ?>) view.get("summary");
        assertThat(summary.get("materialsTotal")).isEqualTo(2);
        assertThat(summary.get("parsed")).isEqualTo(2);
        assertThat(summary.get("kbMapped")).isEqualTo(1);
        assertThat(summary.get("qualificationsTotal")).isEqualTo(5);
        assertThat(summary.get("qualificationsActive")).isEqualTo(2);
        assertThat(summary.get("qualificationsExpiring")).isEqualTo(1);
        assertThat(summary.get("qualificationsInvalid")).isEqualTo(2);
        List<?> rows = (List<?>) view.get("qualifications");
        assertThat(rows).hasSize(5);
        Map<?, ?> expired = (Map<?, ?>) rows.get(2);
        assertThat(expired.get("effective")).isEqualTo(false);
        assertThat(expired.get("effectiveStatus")).isEqualTo("expired");
        assertThat(expired.get("validityLabel")).isEqualTo("已过期");
    }
}
