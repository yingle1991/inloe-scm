package com.inloe.poc.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class ObjectStorageSigV4Test {

    private static final Clock FIXED = Clock.fixed(Instant.parse("2026-12-05T00:00:00Z"), ZoneOffset.UTC);

    @Test
    void presignPutContainsSigV4QueryAndFixedExpiry() {
        SigV4Signer signer = new SigV4Signer("AKIDEXAMPLE", "secret", "us-east-1", FIXED);
        SigV4Signer.Presigned presigned = signer.presign(
                "PUT", URI.create("http://127.0.0.1:9100/inloe-staging/tenant_001/project_001/file_1.txt"),
                Duration.ofSeconds(600));

        assertThat(presigned.url())
                .startsWith("http://127.0.0.1:9100/inloe-staging/tenant_001/project_001/file_1.txt?")
                .contains("X-Amz-Algorithm=AWS4-HMAC-SHA256")
                .contains("X-Amz-Expires=600")
                .contains("X-Amz-SignedHeaders=host")
                .contains("X-Amz-Date=20261205T000000Z")
                .containsPattern("X-Amz-Signature=[0-9a-f]{64}$");
        assertThat(presigned.expiresAt()).isEqualTo(Instant.parse("2026-12-05T00:10:00Z"));
    }

    @Test
    void presignEncodesUnsafeKeySegmentsWithoutLosingSlashes() {
        SigV4Signer signer = new SigV4Signer("ak", "sk", "us-east-1", FIXED);
        String encoded = SigV4Signer.encodeKey("tenant_001/project_001/task 1/招标 文件.pdf");
        assertThat(encoded).startsWith("tenant_001/project_001/");
        assertThat(encoded).contains("task%201").contains("%E6%8B%9B%E6%A0%87%20");
        assertThat(encoded.split("/")).hasSize(4);
    }

    @Test
    void objectKeyScopeRejectsCrossTenantAndTraversal() {
        String key = ObjectKeys.taskKey("tenant_001", "project_001", "task_1", "file_1");
        assertThat(ObjectKeys.requireScoped("tenant_001", "project_001", key)).isEqualTo(key);
        assertThat(ObjectKeys.incomingKey("tenant_001", "project_001", "file_1"))
                .isEqualTo("tenant_001/project_001/_incoming/file_1");

        assertThatThrownBy(() -> ObjectKeys.requireScoped("tenant_002", "project_101", key))
                .isInstanceOfSatisfying(ObjectStorageException.class,
                        e -> assertThat(e.code()).isEqualTo(ObjectStorageException.SCOPE_DENIED));
        assertThatThrownBy(() -> ObjectKeys.requireScoped("tenant_001", "project_001", "tenant_001/project_001/../x"))
                .isInstanceOfSatisfying(ObjectStorageException.class,
                        e -> assertThat(e.code()).isEqualTo(ObjectStorageException.OBJECT_KEY_INVALID));
        assertThatThrownBy(() -> ObjectKeys.requireScoped("tenant_001", "project_001", "/tenant_001/project_001/x"))
                .isInstanceOfSatisfying(ObjectStorageException.class,
                        e -> assertThat(e.code()).isEqualTo(ObjectStorageException.OBJECT_KEY_INVALID));
    }

    @Test
    void serviceRejectsOutOfScopeBeforeTouchingStorage() {
        ObjectStorageClient neverCalled = new ObjectStorageClient() {
            @Override
            public void ensureBucket() {
                throw new AssertionError("不应访问存储");
            }

            @Override
            public PresignedUrl presignPut(String key, String contentType) {
                throw new AssertionError("不应访问存储");
            }

            @Override
            public PresignedUrl presignGet(String key) {
                throw new AssertionError("不应访问存储");
            }

            @Override
            public PresignedUrl presignGetInternal(String key) {
                throw new AssertionError("不应访问存储");
            }

            @Override
            public void put(String key, byte[] content, String contentType) {
                throw new AssertionError("不应访问存储");
            }

            @Override
            public ObjectStat head(String key) {
                throw new AssertionError("不应访问存储");
            }

            @Override
            public java.io.InputStream open(String key) {
                throw new AssertionError("不应访问存储");
            }

            @Override
            public void delete(String key) {
                throw new AssertionError("不应访问存储");
            }
        };
        ObjectStorageService service = new ObjectStorageService(neverCalled, props(true));
        assertThatThrownBy(() -> service.head("tenant_002", "project_101", "tenant_001/project_001/x"))
                .isInstanceOfSatisfying(ObjectStorageException.class,
                        e -> assertThat(e.code()).isEqualTo(ObjectStorageException.SCOPE_DENIED));
    }

    @Test
    void presignUsesPublicEndpointWhileBucketOpsStayInternal() {
        ObjectStorageProperties containerized = new ObjectStorageProperties(
                true, "http://minio:9000", "http://127.0.0.1:9102", "us-east-1", "inloe-staging",
                "ak", "sk", true, 600, 20L * 1024 * 1024);
        String url = new S3ObjectStorageClient(containerized)
                .presignPut("tenant_001/project_001/a.txt", "text/plain").url();
        assertThat(url).startsWith("http://127.0.0.1:9102/inloe-staging/tenant_001/project_001/a.txt?");

        String internal = new S3ObjectStorageClient(containerized)
                .presignGetInternal("tenant_001/project_001/a.txt").url();
        assertThat(internal).startsWith("http://minio:9000/inloe-staging/tenant_001/project_001/a.txt?");

        String fallback = new S3ObjectStorageClient(props(true))
                .presignGet("tenant_001/project_001/a.txt").url();
        assertThat(fallback).startsWith("http://127.0.0.1:9100/inloe-staging/tenant_001/project_001/a.txt?");
    }

    private static ObjectStorageProperties props(boolean enabled) {
        return new ObjectStorageProperties(
                enabled, "http://127.0.0.1:9100", null, "us-east-1", "inloe-staging",
                "ak", "sk", true, 600, 20L * 1024 * 1024);
    }
}
