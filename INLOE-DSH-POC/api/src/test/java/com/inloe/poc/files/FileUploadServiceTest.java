package com.inloe.poc.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.persistence.DocumentRecord;
import com.inloe.poc.persistence.DocumentStore;
import com.inloe.poc.storage.ObjectStorageClient;
import com.inloe.poc.storage.ObjectStorageException;
import com.inloe.poc.storage.ObjectStorageProperties;
import com.inloe.poc.storage.ObjectStorageService;
import com.inloe.poc.web.ApiDtos;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

class FileUploadServiceTest {

    private final FakeClient client = new FakeClient();
    private final InMemoryDocumentStore documents = new InMemoryDocumentStore();
    private final FileUploadService service = new FileUploadService(
            new ObjectStorageService(client, props()), props(), documents);

    @Test
    void presignCreatesIncomingKeyAndPendingRow() {
        byte[] content = "abcd".getBytes(StandardCharsets.UTF_8);
        Map<String, Object> response = service.presign(submitter("project_001"), request(content, "data/招标文件.pdf"));

        String fileId = String.valueOf(response.get("fileId"));
        assertThat(fileId).startsWith("doc_").hasSize(26);
        assertThat(response.get("storageKey"))
                .isEqualTo("tenant_001/project_001/_incoming/" + fileId);
        assertThat(String.valueOf(response.get("uploadUrl")))
                .startsWith("http://127.0.0.1:9100/inloe-staging/tenant_001/project_001/_incoming/" + fileId)
                .contains("X-Amz-Signature=");
        assertThat(response.get("headers")).isEqualTo(Map.of("Content-Type", "application/pdf"));

        DocumentRecord pending = documents.byId.get(fileId);
        assertThat(pending).isNotNull();
        assertThat(pending.status()).isEqualTo("PARSING");
        assertThat(pending.filename()).isEqualTo("招标文件.pdf");
        assertThat(pending.createdBy()).isEqualTo("u_submitter");
        assertThat(pending.sha256()).isEqualTo(sha256(content));
    }

    @Test
    void presignAcceptsXlsxForBidBoq() {
        byte[] content = "xlsx".getBytes(StandardCharsets.UTF_8);
        String xlsx = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

        Map<String, Object> response = service.presign(submitter("project_001"),
                new ApiDtos.PresignRequest("project_001", "报价清单.xlsx", xlsx,
                        (long) content.length, sha256(content)));

        assertThat(response.get("headers")).isEqualTo(Map.of("Content-Type", xlsx));
        assertThat(documents.byId.get(String.valueOf(response.get("fileId"))).contentType()).isEqualTo(xlsx);
    }

    @Test
    void presignRejectsApproverAndForeignProject() {
        assertThatThrownBy(() -> service.presign(approver(), request("abcd".getBytes(StandardCharsets.UTF_8), "a.pdf")))
                .isInstanceOf(AccessDeniedException.class);

        assertThatThrownBy(() -> service.presign(
                submitter("project_001"), request("abcd".getBytes(StandardCharsets.UTF_8), "a.pdf", "project_101")))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void completeVerifiesAndMarksReady() {
        byte[] content = "abcd".getBytes(StandardCharsets.UTF_8);
        String fileId = String.valueOf(service.presign(submitter("project_001"), request(content, "a.pdf")).get("fileId"));
        client.objects.put("tenant_001/project_001/_incoming/" + fileId, content);
        client.types.put("tenant_001/project_001/_incoming/" + fileId, "application/pdf");

        Map<String, Object> ready = service.complete(submitter("project_001"), fileId);

        assertThat(ready.get("status")).isEqualTo("READY");
        assertThat(ready.get("sizeBytes")).isEqualTo((long) content.length);
        assertThat(ready.get("etag")).isEqualTo("etag-4");
        assertThat(documents.byId.get(fileId).status()).isEqualTo("READY");
        assertThat(client.objects).containsKey("tenant_001/project_001/_incoming/" + fileId);
    }

    @Test
    void completeDeletesObjectAndMarksFailedOnHashMismatch() {
        byte[] expected = "abcd".getBytes(StandardCharsets.UTF_8);
        String fileId = String.valueOf(service.presign(submitter("project_001"), request(expected, "a.pdf")).get("fileId"));
        String key = "tenant_001/project_001/_incoming/" + fileId;
        client.objects.put(key, "abce".getBytes(StandardCharsets.UTF_8));
        client.types.put(key, "application/pdf");

        assertThatThrownBy(() -> service.complete(submitter("project_001"), fileId))
                .isInstanceOfSatisfying(FileApiException.class, e -> {
                    assertThat(e.status()).isEqualTo(422);
                    assertThat(e.code()).isEqualTo(ObjectStorageException.OBJECT_HASH_MISMATCH);
                });
        assertThat(documents.byId.get(fileId).status()).isEqualTo("FAILED");
        assertThat(client.objects).doesNotContainKey(key);
    }

    @Test
    void adminReadsTenantFilesButNotOtherTenant() {
        byte[] content = "abcd".getBytes(StandardCharsets.UTF_8);
        String fileId = String.valueOf(service.presign(submitter("project_001"), request(content, "a.pdf")).get("fileId"));

        assertThat(service.get(admin(), fileId).get("fileId")).isEqualTo(fileId);
        assertThatThrownBy(() -> service.get(approver(), fileId))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.get(admin("tenant_002"), fileId))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void adminPresignRequiresProject() {
        assertThatThrownBy(() -> service.presign(admin(), request("abcd".getBytes(StandardCharsets.UTF_8), "a.pdf", null)))
                .isInstanceOfSatisfying(FileApiException.class, e -> {
                    assertThat(e.status()).isEqualTo(400);
                    assertThat(e.code()).isEqualTo("PROJECT_REQUIRED");
                });
        assertThat(service.presign(admin(), request("abcd".getBytes(StandardCharsets.UTF_8), "a.pdf", "project_101"))
                .get("storageKey")).asString().startsWith("tenant_001/project_101/_incoming/");
    }

    @Test
    void completeRejectsOtherSubmitterAndMissingObject() {
        byte[] content = "abcd".getBytes(StandardCharsets.UTF_8);
        String fileId = String.valueOf(service.presign(submitter("project_001"), request(content, "a.pdf")).get("fileId"));

        assertThatThrownBy(() -> service.complete(submitter("project_001", "u_other"), fileId))
                .isInstanceOf(AccessDeniedException.class);

        assertThatThrownBy(() -> service.complete(submitter("project_001"), fileId))
                .isInstanceOfSatisfying(FileApiException.class, e -> {
                    assertThat(e.status()).isEqualTo(404);
                    assertThat(e.code()).isEqualTo(ObjectStorageException.OBJECT_NOT_FOUND);
                });
    }

    private static ApiDtos.PresignRequest request(byte[] content, String filename) {
        return request(content, filename, "project_001");
    }

    private static ApiDtos.PresignRequest request(byte[] content, String filename, String projectId) {
        return new ApiDtos.PresignRequest(
                projectId, filename, "application/pdf", (long) content.length, sha256(content));
    }

    private static PilotUserPrincipal submitter(String projectId) {
        return submitter(projectId, "u_submitter");
    }

    private static PilotUserPrincipal submitter(String projectId, String userId) {
        return new PilotUserPrincipal(
                userId, userId, "x", "提交人", "tenant_001", projectId, "SUBMITTER", true, null);
    }

    private static PilotUserPrincipal approver() {
        return new PilotUserPrincipal(
                "u_approver", "approver1", "x", "审批人", "tenant_001", "project_001", "APPROVER", true, null);
    }

    private static PilotUserPrincipal admin() {
        return admin("tenant_001");
    }

    private static PilotUserPrincipal admin(String tenantId) {
        return new PilotUserPrincipal(
                "u_admin", "admin", "x", "管理员", tenantId, null, "ADMIN", true, null);
    }

    private static ObjectStorageProperties props() {
        return new ObjectStorageProperties(
                true, "http://127.0.0.1:9100", null, "us-east-1", "inloe-staging",
                "ak", "sk", true, 600, 20L * 1024 * 1024);
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static final class FakeClient implements ObjectStorageClient {

        private final Map<String, byte[]> objects = new HashMap<>();
        private final Map<String, String> types = new HashMap<>();

        @Override
        public void ensureBucket() {
        }

        @Override
        public PresignedUrl presignPut(String key, String contentType) {
            return new PresignedUrl("http://127.0.0.1:9100/inloe-staging/" + key
                    + "?X-Amz-Algorithm=AWS4-HMAC-SHA256&X-Amz-Signature=stub", Instant.parse("2026-12-05T00:10:00Z"));
        }

        @Override
        public PresignedUrl presignGet(String key) {
            return presignPut(key, types.get(key));
        }

        @Override
        public PresignedUrl presignGetInternal(String key) {
            return presignGet(key);
        }

        @Override
        public void put(String key, byte[] content, String contentType) {
            objects.put(key, content);
            types.put(key, contentType);
        }

        @Override
        public ObjectStat head(String key) {
            byte[] bytes = objects.get(key);
            if (bytes == null) {
                throw new ObjectStorageException(ObjectStorageException.OBJECT_NOT_FOUND, "missing " + key);
            }
            return new ObjectStat(bytes.length, types.get(key), "etag-" + bytes.length);
        }

        @Override
        public InputStream open(String key) {
            byte[] bytes = objects.get(key);
            if (bytes == null) {
                throw new ObjectStorageException(ObjectStorageException.OBJECT_NOT_FOUND, "missing " + key);
            }
            return new ByteArrayInputStream(bytes);
        }

        @Override
        public void delete(String key) {
            objects.remove(key);
            types.remove(key);
        }
    }

    private static final class InMemoryDocumentStore implements DocumentStore {

        private final Map<String, DocumentRecord> byId = new HashMap<>();
        private final List<String> linked = new ArrayList<>();

        @Override
        public void createPending(DocumentRecord document) {
            byId.put(document.documentId(), document);
        }

        @Override
        public Optional<DocumentRecord> find(String documentId) {
            return Optional.ofNullable(byId.get(documentId));
        }

        @Override
        public void markReady(String documentId, String etag, long sizeBytes, String contentType) {
            DocumentRecord d = byId.get(documentId);
            byId.put(documentId, new DocumentRecord(
                    d.documentId(), d.tenantId(), d.projectId(), d.filename(), contentType, sizeBytes,
                    d.sha256(), d.storageKey(), "READY", etag, d.createdBy(), d.taskId(), d.runtimeFileId()));
        }

        @Override
        public void markFailed(String documentId, String reason) {
            DocumentRecord d = byId.get(documentId);
            byId.put(documentId, new DocumentRecord(
                    d.documentId(), d.tenantId(), d.projectId(), d.filename(), d.contentType(), d.sizeBytes(),
                    d.sha256(), d.storageKey(), "FAILED", d.etag(), d.createdBy(), d.taskId(), d.runtimeFileId()));
        }

        @Override
        public void linkTask(String documentId, String taskId, String runtimeFileId) {
            DocumentRecord d = byId.get(documentId);
            byId.put(documentId, new DocumentRecord(
                    d.documentId(), d.tenantId(), d.projectId(), d.filename(), d.contentType(), d.sizeBytes(),
                    d.sha256(), d.storageKey(), d.status(), d.etag(), d.createdBy(), taskId, runtimeFileId));
            linked.add(documentId + "->" + runtimeFileId);
        }
    }
}
