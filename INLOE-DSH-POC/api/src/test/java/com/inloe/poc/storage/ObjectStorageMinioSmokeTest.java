package com.inloe.poc.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * 真实 MinIO 冒烟：预签名直传 → HEAD → 预签名下载 → SHA-256 校验；异常路径删除对象。
 * 启用：INLOE_TEST_MINIO=1 INLOE_OBJECT_STORAGE_ENDPOINT=... \
 *       INLOE_OBJECT_STORAGE_ACCESS_KEY=... INLOE_OBJECT_STORAGE_SECRET_KEY=... \
 *       （可选 INLOE_OBJECT_STORAGE_BUCKET、INLOE_TEST_MINIO_BYTES）
 */
@EnabledIfEnvironmentVariable(named = "INLOE_TEST_MINIO", matches = "1")
class ObjectStorageMinioSmokeTest {

    private static final String TENANT = "tenant_001";
    private static final String PROJECT = "project_001";

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final List<String> uploaded = new ArrayList<>();
    private ObjectStorageProperties props;
    private ObjectStorageClient client;
    private ObjectStorageService service;

    @BeforeEach
    void setUp() {
        String endpoint = env("INLOE_OBJECT_STORAGE_ENDPOINT", "http://127.0.0.1:9100");
        String bucket = env("INLOE_OBJECT_STORAGE_BUCKET", "inloe-staging");
        String region = env("INLOE_OBJECT_STORAGE_REGION", "us-east-1");
        String accessKey = System.getenv("INLOE_OBJECT_STORAGE_ACCESS_KEY");
        String secretKey = System.getenv("INLOE_OBJECT_STORAGE_SECRET_KEY");
        String publicEndpoint = System.getenv("INLOE_OBJECT_STORAGE_PUBLIC_ENDPOINT");
        props = new ObjectStorageProperties(
                true, endpoint, publicEndpoint, region, bucket, accessKey, secretKey, true, 60, 20L * 1024 * 1024);
        client = new S3ObjectStorageClient(props);
        service = new ObjectStorageService(client, props);
        client.ensureBucket();
    }

    @AfterEach
    void cleanUp() {
        for (String key : uploaded) {
            try {
                service.delete(TENANT, PROJECT, key);
            } catch (RuntimeException ignored) {
                // 已被校验失败逻辑删除
            }
        }
    }

    @Test
    void presignPutHeadGetAndVerify() throws Exception {
        int size = Integer.parseInt(env("INLOE_TEST_MINIO_BYTES", "2097152"));
        byte[] payload = new byte[size];
        for (int i = 0; i < size; i++) {
            payload[i] = (byte) (i * 31);
        }
        String key = newKey("upload.bin");
        ObjectStorageClient.PresignedUrl put = service.presignPut(TENANT, PROJECT, key, "application/octet-stream");
        HttpResponse<String> putRes = put(put.url(), payload, "application/octet-stream");
        assertThat(putRes.statusCode()).isEqualTo(200);

        ObjectStorageClient.ObjectStat stat = service.head(TENANT, PROJECT, key);
        assertThat(stat.size()).isEqualTo(size);
        assertThat(stat.contentType()).startsWith("application/octet-stream");

        HttpResponse<byte[]> getRes = http.send(
                HttpRequest.newBuilder(URI.create(service.presignGet(TENANT, PROJECT, key).url())).GET().build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertThat(getRes.statusCode()).isEqualTo(200);
        assertThat(getRes.body()).isEqualTo(payload);

        ObjectStorageClient.ObjectStat verified =
                service.verifyUpload(TENANT, PROJECT, key, size, sha256(payload), "application/octet-stream");
        assertThat(verified.size()).isEqualTo(size);
        service.delete(TENANT, PROJECT, key);
        assertThatThrownBy(() -> service.head(TENANT, PROJECT, key))
                .isInstanceOfSatisfying(ObjectStorageException.class,
                        e -> assertThat(e.code()).isEqualTo(ObjectStorageException.OBJECT_NOT_FOUND));
    }

    @Test
    void wrongHashDeletesObject() throws Exception {
        byte[] payload = "hash-mismatch".getBytes();
        String key = newKey("bad-hash.txt");
        upload(key, payload, "text/plain");

        assertThatThrownBy(() -> service.verifyUpload(TENANT, PROJECT, key, payload.length, sha256(new byte[] {1, 2}), "text/plain"))
                .isInstanceOfSatisfying(ObjectStorageException.class,
                        e -> assertThat(e.code()).isEqualTo(ObjectStorageException.OBJECT_HASH_MISMATCH));
        assertThatThrownBy(() -> service.head(TENANT, PROJECT, key))
                .isInstanceOfSatisfying(ObjectStorageException.class,
                        e -> assertThat(e.code()).isEqualTo(ObjectStorageException.OBJECT_NOT_FOUND));
    }

    @Test
    void contentTypeMismatchDeletesObject() throws Exception {
        byte[] payload = "content-type".getBytes();
        String key = newKey("bad-type.txt");
        upload(key, payload, "text/plain");

        assertThatThrownBy(() -> service.verifyUpload(TENANT, PROJECT, key, payload.length, sha256(payload), "application/pdf"))
                .isInstanceOfSatisfying(ObjectStorageException.class,
                        e -> assertThat(e.code()).isEqualTo(ObjectStorageException.OBJECT_CONTENT_TYPE_MISMATCH));
    }

    @Test
    void expiredPresignedUrlIsRejected() throws Exception {
        byte[] payload = "expired".getBytes();
        String key = newKey("expired.txt");
        upload(key, payload, "text/plain");

        ObjectStorageProperties shortTtl = new ObjectStorageProperties(
                true, props.endpoint(), props.publicEndpoint(), props.region(), props.bucket(),
                props.accessKey(), props.secretKey(), true, 1, props.maxObjectBytes());
        String url = new S3ObjectStorageClient(shortTtl).presignGet(key).url();
        Thread.sleep(1600);
        HttpResponse<String> res = http.send(
                HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(res.statusCode()).isEqualTo(403);
    }

    private void upload(String key, byte[] payload, String contentType) throws Exception {
        String url = service.presignPut(TENANT, PROJECT, key, contentType).url();
        HttpResponse<String> res = put(url, payload, contentType);
        assertThat(res.statusCode()).isEqualTo(200);
        uploaded.add(key);
    }

    private HttpResponse<String> put(String url, byte[] payload, String contentType) throws Exception {
        return http.send(
                HttpRequest.newBuilder(URI.create(url))
                        .header("Content-Type", contentType)
                        .PUT(HttpRequest.BodyPublishers.ofByteArray(payload))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private String newKey(String file) {
        String key = ObjectKeys.taskKey(TENANT, PROJECT, "task_smoke_" + UUID.randomUUID().toString().replace("-", ""), file);
        uploaded.add(key);
        return key;
    }

    private static String sha256(byte[] data) throws Exception {
        StringBuilder out = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(data)) {
            out.append(Character.forDigit((b >> 4) & 0x0f, 16)).append(Character.forDigit(b & 0x0f, 16));
        }
        return out.toString();
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }
}
